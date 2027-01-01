package dev.terncode.connect

import java.io.IOException
import java.net.Proxy
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionSpec
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Plan 4.4.8: every free-text field names Tern Code. There is no field for T3's package name or Clerk's SDK version. */
class ConnectIdentity(val userAgent: String, val clientLabel: String) {
    val deviceType = "mobile"
    val os = "Android"
}

/** Hosts this process may talk to. A host is added only after the user agreed to it. */
class HostPolicy(private val loopbackAllowed: Boolean) {
    private val allowed = ConcurrentHashMap.newKeySet<String>()

    fun allow(url: HttpUrl) {
        if (!acceptable(url)) throw ConnectFailure("address", null, "host_not_allowed", if (url.isHttps) "loopback" else "plain_http")
        allowed.add(url.origin())
    }

    fun permits(url: HttpUrl) = acceptable(url) && url.origin() in allowed

    private fun acceptable(url: HttpUrl) = if (url.isLoopback()) loopbackAllowed else url.isHttps
}

/** The local clock, corrected per host by the `Date` header of its answers. Proofs may be 300 s off (plan 4.4.6). */
class ServerClock(private val nowMillis: () -> Long = System::currentTimeMillis) {
    private val offsets = ConcurrentHashMap<String, Long>()

    fun epochSeconds(url: HttpUrl): Long = Math.floorDiv(nowMillis(), 1000L) + (offsets[url.origin()] ?: 0)

    /** Returns true when the offset changed enough for a repeated request to make sense. */
    fun learn(url: HttpUrl, date: String?): Boolean {
        val server = runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond() }.getOrNull() ?: return false
        val measured = server - Math.floorDiv(nowMillis(), 1000L)
        if (abs(measured) > MAX_OFFSET) return false
        // The header has whole seconds and some latency: a small difference is no difference.
        val offset = if (abs(measured) <= 5) 0 else measured
        val before = offsets.put(url.origin(), offset) ?: 0
        return abs(offset - before) > 5
    }

    fun offsetSeconds(url: HttpUrl): Long = offsets[url.origin()] ?: 0

    private companion object { const val MAX_OFFSET = 86_400L }
}

class Reply(val status: Int, val body: String, val ms: Long, private val response: Response) {
    val ok get() = status in 200..299

    /** True when this answer moved the clock offset of its host by more than a few seconds. */
    var clockMoved = false

    fun header(name: String): String? = response.header(name)
    fun json(step: String): JsonObject = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
        ?: throw ConnectFailure(step, status, ConnectFailure.NOT_THE_SERVICE)
    fun failure(step: String) = ConnectFailure.of(step, status, body, header("retry-after"), header("cf-ray") != null || header("cf-mitigated") != null)
    fun orThrow(step: String): Reply = if (ok) this else throw failure(step)
}

/**
 * The only way out for sign-in and machine calls: agreed hosts, HTTPS (or loopback), no redirects, no proxy, no
 * cookies, no silent repeats ([NoRepeat]), no contact before the time a service named ([RetryHolds]), bounded answers.
 */
class ConnectHttp(
    val identity: ConnectIdentity,
    val policy: HostPolicy,
    val clock: ServerClock = ServerClock(),
    private val holds: RetryHolds = RetryHolds(),
    private val onSecret: (Secret) -> Unit = {},
    private val onTiming: (step: String, status: Int, ms: Long) -> Unit = { _, _, _ -> },
    /** Tests put an answering end here. */
    base: OkHttpClient.Builder = OkHttpClient.Builder(),
    /** False where the policy refuses loopback anyway: the specs are then those of the app's other client, whose connections are shared. */
    cleartext: Boolean = true,
) {
    private val guard = Interceptor { chain ->
        if (!policy.permits(chain.request().url)) throw HostRefused()
        chain.proceed(chain.request().newBuilder().header("user-agent", identity.userAgent).build())
    }

    /** Also used for the machine's socket, so the same guard applies there. */
    val client: OkHttpClient = NoRepeat.install(base)
        .followRedirects(false).followSslRedirects(false)
        .proxy(Proxy.NO_PROXY)
        .connectionSpecs(if (cleartext) listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.CLEARTEXT) else listOf(ConnectionSpec.MODERN_TLS))
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS)
        .addInterceptor(guard)
        .build()

    /** Marks a value as secret. Tests and the CLI listen, to prove that it never reaches an output. */
    fun secret(text: String): Secret = Secret(text).also(onSecret)

    /** A wait that a service named inside an answer. */
    fun hold(url: HttpUrl, seconds: Int) = holds.learn(url, 429, seconds.toString())

    /** By origin, when it answered last: its connection is open still. */
    private val answered = ConcurrentHashMap<String, Long>()

    /**
     * [url]'s host is about to be asked, once another has answered: its connection is opened meanwhile. Nothing of the
     * user's is in what is sent, and whatever comes of it, the real request goes its own way.
     */
    fun openAhead(url: HttpUrl) {
        val isOpen = answered[url.origin()]?.let { System.nanoTime() - it < STAYS_OPEN } == true
        if (isOpen || holds.left(url) != null) return
        client.newCall(Request.Builder().url(url).head().build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    fun send(step: String, request: Request): Reply {
        holds.left(request.url)?.let { throw ConnectFailure(step, null, ConnectFailure.WAIT_FIRST, retryAfterSeconds = it) }
        val started = System.nanoTime()
        val reply = try {
            client.newCall(request).execute().use { response ->
                if (response.body.contentLength() > MAX_BODY) throw ConnectFailure(step, response.code, ConnectFailure.NOT_THE_SERVICE, "too_large")
                val text = response.peekBody(MAX_BODY).string()
                if (text.length.toLong() >= MAX_BODY) throw ConnectFailure(step, response.code, ConnectFailure.NOT_THE_SERVICE, "too_large")
                Reply(response.code, text, (System.nanoTime() - started) / 1_000_000, response)
            }
        } catch (_: HostRefused) {
            throw ConnectFailure(step, null, "host_not_allowed")
        } catch (e: IOException) {
            throw ConnectFailure.network(step, e)
        }
        answered[request.url.origin()] = System.nanoTime()
        onTiming(step, reply.status, reply.ms)
        reply.clockMoved = clock.learn(request.url, reply.header("date"))
        holds.learn(request.url, reply.status, reply.header("retry-after"))
        if (reply.status in 300..399) throw ConnectFailure(step, reply.status, "redirect_refused")
        return reply
    }

    /** Connections of the old network are not worth a try. */
    fun networkChanged() {
        answered.clear()
        client.connectionPool.evictAll()
    }

    fun close() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }

    private class HostRefused : IOException()

    private companion object {
        const val MAX_BODY = 1L * 1024 * 1024

        /** OkHttp closes one that was idle for five minutes. */
        const val STAYS_OPEN = 240_000_000_000L
    }
}
