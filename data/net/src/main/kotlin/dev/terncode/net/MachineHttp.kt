package dev.terncode.net

import dev.terncode.calls.RemoteFile
import dev.terncode.connect.ConnectFailure
import dev.terncode.sync.Cancellable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import okio.buffer
import okio.sink

/** A request that is under way somewhere, and can be let go. */
internal class Cancelling : Cancellable {
    private var call: Call? = null

    @get:Synchronized
    var isCancelled = false
        private set

    /** False: it was let go already. */
    @Synchronized
    fun take(next: Call): Boolean {
        call = next
        return !isCancelled && !isRefused
    }

    private var ended: (() -> Unit)? = null

    /** [work] is done when it is let go, at once if it was already. */
    fun onCancel(work: () -> Unit) {
        val isLate = synchronized(this) {
            ended = work
            isCancelled
        }
        if (isLate) work()
    }

    private var isRefused = false

    /** No call is made any more; whoever waits is told that it failed. */
    @Synchronized
    fun refuse() {
        isRefused = true
    }

    /** The call ends; whoever waits for it is told that it failed. */
    fun cut() = synchronized(this) { call }?.cancel() ?: Unit

    override fun cancel() {
        val (running, work) = synchronized(this) {
            isCancelled = true
            call to ended
        }
        running?.cancel()
        work?.invoke()
    }
}

internal class HttpAnswer(val status: Int, val body: String, private val response: Response) {
    val isOk get() = status in 200..299

    fun header(name: String): String? = response.header(name)

    /** Throws when the answer is not JSON: somebody else answered. */
    fun json(step: String): JsonObject = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: throw ConnectFailure(step, status, ConnectFailure.NOT_THE_SERVICE)

    fun failure(step: String): ConnectFailure = ConnectFailure.of(step, status, body, header("retry-after"))
}

/** Blocking requests of one step each, with bounded answers. Failures carry a name and a status, never a body or an address. */
internal class MachineHttp(private val engine: NetEngine) {
    /**
     * [socket]: by the kind of connection a socket upgrades, which it can take over then. [again]: the same request for a second
     * try, with a proof of its own, since a machine takes each only once.
     */
    fun send(step: String, request: Request, limits: Limits, cancelling: Cancelling?, socket: Boolean = false, fresh: Boolean = false, again: () -> Request = { request }): HttpAnswer {
        engine.settle()
        if (!socket && !fresh && engine.isQuiet(request.url)) {
            // It may be gone. What only reads tries it for a moment, since a new connection costs round trips. The rest is not
            // sent twice, so it goes over a new one.
            if (request.method == "GET") try {
                return once(step, limits.on(request, WARY), limits, cancelling, socket = false, fresh = false)
            } catch (e: ConnectFailure) {
                if (e.code != "network_timeout" || cancelling?.isCancelled == true) throw e
            }
            engine.dropIdle()
            if (request.method == "GET") return once(step, limits.on(again()), limits, cancelling, socket = false, fresh = false)
        }
        return once(step, limits.on(request), limits, cancelling, socket, fresh)
    }

    private fun once(step: String, request: Request, limits: Limits, cancelling: Cancelling?, socket: Boolean, fresh: Boolean): HttpAnswer {
        val call = if (fresh) engine.freshCall(request, limits.millis) else if (socket) engine.socketCall(request, limits.millis) else engine.call(request, limits.millis)
        if (cancelling != null && !cancelling.take(call)) throw ConnectFailure(step, null, "cancelled")
        val answer = try {
            call.execute().use { response ->
                engine.answered(request.url)
                // It lives: what follows may take the time it always may.
                if (request.tag(Silence::class.java) === WARY) response.body.source().timeout().timeout(limits.silence?.read?.toLong() ?: NetEngine.READ_SECONDS, TimeUnit.SECONDS)
                HttpAnswer(response.code, read(step, response, limits.bytes), response)
            }
        } catch (e: IOException) {
            throw ConnectFailure.network(step, e)
        } catch (_: OutOfMemoryError) {
            throw ConnectFailure(step, null, ConnectFailure.NOT_THE_SERVICE, "too_large")
        }
        engine.clock.learn(request.url, answer.header("date"))
        return answer
    }

    /** Into a file; false for an answer that is not OK, not whole or too large. */
    fun download(step: String, request: Request, limits: Limits, into: File, cancelling: Cancelling): Boolean {
        if (engine.isQuiet(request.url)) engine.dropIdle()
        val call = engine.call(limits.on(request), limits.millis)
        if (!cancelling.take(call)) return false
        try {
            return call.execute().use { response ->
                engine.answered(request.url)
                if (!response.isSuccessful) return false
                val source = response.body.source()
                var bytes = 0L
                into.sink().buffer().use { sink ->
                    while (true) {
                        val n = source.read(sink.buffer, PART)
                        if (n < 0) break
                        bytes += n
                        if (bytes > limits.bytes) return false
                        sink.emitCompleteSegments()
                    }
                }
                bytes > 0
            }
        } catch (e: IOException) {
            throw ConnectFailure.network(step, e)
        }
    }

    /**
     * From byte [from] on, as it is read; null when it is refused. No limit on all of it, in bytes or in time, only on the
     * [Silence]. By HTTP/1.1: a player that is paused does not read, and one that shares its connection would fill the memory
     * and hold the others up.
     */
    fun open(step: String, url: HttpUrl, from: Long, cancelling: Cancelling): RemoteFile.Part? {
        if (engine.isQuiet(url)) engine.dropIdle()
        val request = Request.Builder().url(url).header("Range", "bytes=$from-").header("Accept-Encoding", "identity").tag(Silence::class.java, FILE).build()
        val call = engine.socketCall(request, 0)
        if (!cancelling.take(call)) throw ConnectFailure(step, null, "cancelled")
        val response = try {
            call.execute()
        } catch (e: IOException) {
            throw ConnectFailure.network(step, e)
        }
        engine.answered(url)
        val (at, total) = when (response.code) {
            206 -> RemoteFile.rangeOf(response.header("Content-Range"))
            200 -> 0L to response.body.contentLength()
            // Nothing of a file that is empty.
            416 -> (if (from == 0L && response.header("Content-Range") == "bytes */0") 0L else -1L) to 0L
            else -> -1L to -1L
        }
        if (at in 0..from) {
            val body = Body(if (response.code == 416) ByteArray(0).inputStream() else response.body.byteStream(), response)
            return RemoteFile.Part(at, total, body) {
                call.cancel()
                body.close()
            }
        }
        response.close()
        if (response.code >= 500 || response.code == 408 || response.code == 429) throw ConnectFailure(step, response.code, "http_status")
        return null
    }

    /** It is ended on another thread than it is read on: that waits for the read, which the cancelled call has ended. */
    private class Body(private val from: InputStream, private val response: Response) : InputStream() {
        @Synchronized
        override fun read(): Int = from.read()

        @Synchronized
        override fun read(b: ByteArray, off: Int, len: Int): Int = from.read(b, off, len)

        @Synchronized
        override fun close() {
            runCatching { response.close() }
        }
    }

    /** Decompressed, as OkHttp does it; so the limit is on what is kept in memory. */
    private fun read(step: String, response: Response, limit: Long): String {
        val source = response.body.source()
        if (source.request(limit + 1)) throw ConnectFailure(step, response.code, ConnectFailure.NOT_THE_SERVICE, "too_large")
        return source.readUtf8()
    }

    /** [millis] for all of it. [silence]: how long nothing may move, where that is not the engine's own limit. */
    class Limits(val millis: Long, val bytes: Long, internal val silence: Silence? = null) {
        fun on(request: Request, silence: Silence? = this.silence): Request = if (silence == null) request else request.newBuilder().tag(Silence::class.java, silence).build()
    }

    /** Seconds without a byte: [read] of the answer, [write] of what is sent. */
    class Silence(val read: Int, val write: Int = read)

    companion object {
        /** For a connection that may be gone. */
        private val WARY = Silence(3)
        val SMALL = Limits(10_000, 1L shl 20)

        /**
         * As T3's client: a window is asked for over the socket when this does not answer in six seconds. One that is coming
         * is waited for: on a slow line it would only begin again.
         */
        val WINDOW = Limits(120_000, 16L shl 20, Silence(6))
        val SHELL = Limits(120_000, 16L shl 20, Silence(20))

        private const val PART = 16L * 1024

        /** Of a file that is played or kept, which may be of any size. */
        private val FILE = Silence(30)

        /** A picture, or a page: T3's own limit of a picture is ten. Not for videos and other files ([open]). */
        val ASSET = Limits(600_000, 25L shl 20, Silence(30))

        /**
         * Fifty megabytes over a slow line. What the phone's own buffer took counts as sent, so on a line of a few kilobytes a
         * second the answer comes minutes after the last byte was written (T3's client has no limit there at all).
         */
        val UPLOAD = Limits(1_800_000, 1L shl 16, Silence(read = 240, write = 60))
    }
}

internal fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() }

internal fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.contentOrNull?.toBooleanStrictOrNull()
