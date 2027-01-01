// The frames are those of T3 Code packages/client-runtime/src/rpc/session.ts at 58a4e59 (MIT, see NOTICE), as docs/spikes/S1.md recorded them.
package dev.terncode.net

import dev.terncode.calls.Answer
import dev.terncode.protocol.frame.Envelope
import dev.terncode.protocol.frame.FrameJoiner
import dev.terncode.protocol.frame.ServerFrame
import dev.terncode.sync.Cancellable
import dev.terncode.sync.ConfigurationValue
import dev.terncode.sync.DecodeLane
import dev.terncode.sync.LinkSocket
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.StreamSink
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.RefusalKind
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/**
 * One RPC socket, from its opening to its end. Nothing survives it: requests are numbered anew on the next one, and what
 * was not answered is told to nobody but the session. Frames are taken apart on OkHttp's reader thread, values are read on
 * the decode pool, and everything is delivered on the sync thread in the order of the wire.
 */
internal class RpcSocket(private val pool: Executor, private val sync: Executor, private var events: SocketEvents?, private val maxMessage: Int = MAX_MESSAGE, private val isBeside: () -> Boolean = { false }, private val said: (Upgrade) -> Unit = {}, private val taken: (String) -> Unit = {}) :
    WebSocketListener(), LinkSocket {
    private class Call(val reply: ((ServerFrame.Exit) -> Unit)?, val stream: Stream?)

    private interface Stream {
        fun chunk(values: List<String>, applied: () -> Unit)

        /** After everything that came before it. */
        fun ended(exit: ServerFrame.Exit)

        fun close()
    }

    private val calls = ConcurrentHashMap<String, Call>()

    /** While [NetTimes] listens: the method and when it went, until its first answer. */
    private val sent = ConcurrentHashMap<String, Pair<String, Long>>()
    private val opened = System.nanoTime()

    /** Requests that were not answered, and streams that go on. */
    val waiting: Int get() = calls.size
    private val nextId = AtomicInteger()
    private val joiner = FrameJoiner()
    private var joining = 0L
    private lateinit var socket: WebSocket

    @Volatile
    private var isOver = false

    /** What happened while nobody listened. On the sync thread. */
    private var isOpen = false
    private var isLost = false

    @Volatile
    override var frames = 0L
        private set

    /** Written by the reader's thread only. */
    @Volatile
    override var received = 0L
        private set

    override val isBesideFile get() = isBeside()

    fun open(client: OkHttpClient, url: HttpUrl): RpcSocket = open(client, Request.Builder().url(url).build())

    fun open(client: OkHttpClient, request: Request): RpcSocket {
        socket = client.newWebSocket(request, this)
        return this
    }

    /** For one that was opened before anybody listened ([OpenTicket]). On the sync thread; what was missed is told after this call. */
    fun listen(to: SocketEvents) {
        events = to
        if (isLost) post { to.closed() } else if (isOpen) onSync { to.opened() }
    }

    // Out

    override fun ping() {
        socket.send(PING)
    }

    fun request(tag: String, payload: String, reply: (ServerFrame.Exit) -> Unit): Cancellable {
        val id = begin(tag, payload, Call(reply, null))
        return Cancellable { calls.remove(id) }
    }

    fun <T> stream(tag: String, payload: String, decode: (String) -> T, sink: StreamSink<T>): Cancellable {
        val stream = Values(decode, sink)
        val id = begin(tag, payload, Call(null, stream))
        return Cancellable {
            stream.close()
            if (calls.remove(id) != null) control("Interrupt", id)
        }
    }

    /** As [stream], for one that may end by itself. What was received is acknowledged when the receiver says so: the server waits for it. */
    fun <T> run(tag: String, payload: String, decode: (String) -> T, received: (List<T>, () -> Unit) -> Unit, ended: (ServerFrame.Exit) -> Unit): Cancellable {
        var got = emptyList<T>()
        val sink = object : StreamSink<T> {
            override fun received(values: List<T>) {
                got = values
            }

            override fun failed(failure: StreamFailure) = ended(BROKEN)
        }
        val stream = Values(decode, sink, ended) { taken ->
            val values = got
            got = emptyList()
            received(values, taken)
        }
        val id = begin(tag, payload, Call(null, stream))
        return Cancellable {
            stream.close()
            if (calls.remove(id) != null) control("Interrupt", id)
        }
    }

    override fun configuration(sink: StreamSink<ConfigurationValue>) {
        stream(Flags.CONFIGURATION, Flags.configuration, Configuration::read, sink)
    }

    private fun begin(tag: String, payload: String, call: Call): String {
        val id = nextId.getAndIncrement().toString()
        calls[id] = call
        if (NetTimes.isOn) sent[id] = tag to System.nanoTime()
        socket.send("""{"_tag":"Request","id":"$id","tag":"$tag","payload":$payload,"headers":[]}""")
        return id
    }

    /** A reply that is not the command's own, or none because the socket takes nothing any more, is no answer. */
    override fun dispatch(command: OutboxCommand, done: (OutboxReply?) -> Unit) {
        val id = nextId.getAndIncrement().toString()
        calls[id] = Call({ exit -> done(Replies.of(exit)) }, null)
        if (NetTimes.isOn) sent[id] = Flags.DISPATCH to System.nanoTime()
        val taken = socket.send("""{"_tag":"Request","id":"$id","tag":"${Flags.DISPATCH}","payload":${command.payload},"headers":[]}""")
        if (!taken && calls.remove(id) != null) onSync { done(null) }
    }

    private fun control(tag: String, id: String) {
        socket.send("""{"_tag":"$tag","requestId":"$id"}""")
    }

    /** At once, not after a closing handshake: what is still in the queue must not go out behind our back. */
    override fun close() {
        isOver = true
        socket.cancel()
        forget()
    }

    private fun forget() {
        for (call in calls.values) call.stream?.close()
        calls.clear()
    }

    private inner class Values<T>(decode: (String) -> T, private val sink: StreamSink<T>, private val whenEnded: ((ServerFrame.Exit) -> Unit)? = null, private val whenApplied: ((() -> Unit) -> Unit)? = null) : Stream {
        private val lane = DecodeLane(pool, sync, decode, object : StreamSink<T> {
            override fun received(values: List<T>) {
                if (!isOver && values.isNotEmpty()) sink.received(values)
            }

            override fun failed(failure: StreamFailure) {
                if (!isOver) sink.failed(failure)
            }
        })

        override fun chunk(values: List<String>, applied: () -> Unit) = lane.received(values) { if (whenApplied == null) applied() else if (!isOver) whenApplied.invoke(applied) }

        override fun ended(exit: ServerFrame.Exit) = lane.received(emptyList()) {
            lane.close()
            if (!isOver) whenEnded?.invoke(exit) ?: sink.failed(Replies.failure(exit))
        }

        override fun close() = lane.close()
    }

    // In, on OkHttp's reader thread

    override fun onOpen(webSocket: WebSocket, response: Response) {
        NetTimes.note { "socket open ${(System.nanoTime() - opened) / 1_000_000}" }
        SocketThreads.reads { lost(webSocket) }
        CountingSockets.watch { received += it }
        onSync {
            isOpen = true
            events?.opened()
        }
        said(Upgrade(response.code, response.header("date")))
    }

    override fun onMessage(webSocket: WebSocket, text: String) {
        frames++
        received++
        CountingSockets.delivered()
        if (isOver) return
        try {
            joining += text.length
            check(joining <= maxMessage) { "a message too large" }
            val whole = joiner.accept(text) ?: return
            joining = 0
            taken(whole)
            Envelope.read(whole) { frame(webSocket, it) }
        } catch (_: RuntimeException) {
            // Not JSON, or not a frame: nothing of this socket can be trusted.
            lost(webSocket)
        } catch (_: OutOfMemoryError) {
            lost(webSocket)
        }
    }

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onMessage(webSocket, bytes.utf8())

    private fun frame(webSocket: WebSocket, frame: ServerFrame) {
        when (frame) {
            is ServerFrame.Chunk -> chunk(frame)
            is ServerFrame.Exit -> exit(frame)
            // It names no request, so each of them can be meant.
            is ServerFrame.Defect -> lost(webSocket)
            ServerFrame.Pong -> Unit
            // A new kind of frame does no harm; one that says no kind is not whole.
            is ServerFrame.Unknown -> checkNotNull(frame.tag) { "a frame without a tag" }
        }
    }

    /** Acknowledged when its values were applied: the server sends eight ahead, no more (S1). */
    private fun chunk(frame: ServerFrame.Chunk) {
        val stream = calls[frame.requestId]?.stream ?: return
        answered(frame.requestId, "first")
        val came = if (NetTimes.isOn) System.nanoTime() else 0L
        stream.chunk(List(frame.values.size, frame::value)) {
            if (!isOver) control("Ack", frame.requestId)
            // The server sends only so far ahead: a late acknowledgement holds the stream back.
            if (came != 0L) (System.nanoTime() - came).let { if (it > SLOW_ACK) NetTimes.note { "ack ${frame.requestId} late=${it / 1_000_000} values=${frame.values.size}" } }
        }
    }

    private fun exit(frame: ServerFrame.Exit) {
        val call = calls.remove(frame.requestId) ?: return
        answered(frame.requestId, "end")
        call.stream?.ended(frame)
        call.reply?.let { reply -> onSync { reply(frame) } }
    }

    private fun answered(id: String, how: String) {
        val (tag, at) = sent.remove(id) ?: return
        NetTimes.note { "rpc $tag $how=${(System.nanoTime() - at) / 1_000_000}" }
    }

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = lost(webSocket)

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = lost(webSocket)

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        lost(webSocket)
        said(Upgrade(response?.code, response?.header("date")))
    }

    private fun lost(webSocket: WebSocket) {
        if (isOver) return
        webSocket.cancel()
        onSync {
            if (isOver) return@onSync
            isOver = true
            isLost = true
            forget()
            events?.closed()
        }
    }

    private fun onSync(task: () -> Unit) = post { if (!isOver) task() }

    private fun post(task: () -> Unit) {
        try {
            sync.execute(task)
        } catch (_: RejectedExecutionException) {
            // The machine's thread has ended: nobody listens.
        }
    }

    companion object {
        /** A value that cannot be read. */
        private val BROKEN = ServerFrame.Exit("", "Failure", null, null, listOf("Die"))
        private const val PING = """{"_tag":"Ping"}"""
        private const val SLOW_ACK = 30_000_000L

        /** In characters, and of T3's parts together. Only after OkHttp has inflated a frame: see data/net/THREATS.md. */
        const val MAX_MESSAGE = 14 * 1024 * 1024
    }
}

/** What the end of a request says. */
internal object Replies {
    /** Null when it does not say whether the command was done: an interrupt or a defect can come after the fact. */
    fun of(exit: ServerFrame.Exit): OutboxReply? = when {
        exit.exitTag == "Success" -> OutboxReply.Accepted(exit.value?.let(::sequence) ?: 0)
        isTyped(exit) -> OutboxReply.Refused(message(exit), kind(exit))
        else -> null
    }

    private fun sequence(value: String): Long? = (runCatching { Json.parseToJsonElement(value) }.getOrNull() as? JsonObject)?.number("sequence")

    /** Of several errors nobody can tell which one ended it. */
    private fun kind(exit: ServerFrame.Exit): RefusalKind = error(exit)?.takeIf { exit.causeTags.size == 1 }?.let(Refusals::kind) ?: RefusalKind.Ambiguous

    private fun isTyped(exit: ServerFrame.Exit) = exit.causeTags.isNotEmpty() && exit.causeTags.all { it == "Fail" }

    fun failure(exit: ServerFrame.Exit): StreamFailure = when {
        isTyped(exit) -> StreamFailure.Refused(message(exit), error(exit)?.text("_tag") == "EnvironmentAuthorizationError")
        exit.causeTags.any { it == "Die" } -> StreamFailure.Defect
        // A stream of ours does not end by itself: the server let go of it.
        else -> StreamFailure.Refused(ENDED)
    }

    /** What a question brought. An interrupt or a defect can come after the fact: it is no answer. */
    fun answer(exit: ServerFrame.Exit): Answer = when {
        exit.exitTag == "Success" -> Answer.Given(exit.value?.let { Json.parseToJsonElement(it) } ?: JsonNull)
        isTyped(exit) -> Answer.Refused(message(exit), error(exit)?.text("_tag"), error(exit))
        else -> Answer.None
    }

    private fun message(exit: ServerFrame.Exit): String = error(exit)?.let { it.text("message")?.ifEmpty { null } ?: it.text("detail")?.ifEmpty { null } ?: it.text("_tag") } ?: REFUSED

    private fun error(exit: ServerFrame.Exit): JsonObject? {
        val cause = exit.cause?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonArray
        return (cause?.firstOrNull() as? JsonObject)?.get("error") as? JsonObject
    }

    private const val REFUSED = "The server refused it."
    private const val ENDED = "The server ended the stream."
}
