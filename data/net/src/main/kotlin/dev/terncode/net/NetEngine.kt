package dev.terncode.net

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ServerClock
import java.io.Closeable
import java.io.IOException
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

/** How the app names itself to a machine. */
class ClientIdentity(val userAgent: String, val clientLabel: String, val version: String) {
    val deviceType = "phone"
    val os = "Android"
}

/**
 * The app's one HTTP client, for all machines, and the threads around it. The client is built at its first use, which must
 * not be on the main thread: [isMainThread] says which that is.
 */
class NetEngine(val identity: ClientIdentity, val clock: ServerClock = ServerClock(), private val isMainThread: () -> Boolean = { false }) : Closeable {
    /** One engine for all that pair and all that connect, so that a new pairing is never overwritten by an old token. */
    internal val tokens = TokenDesk()
    internal val times = MachineTimes()

    /** Requests that wait for the network. Enough for every route of several machines to hang at once. */
    private val io = pool("tern-net", IO_THREADS)

    /** Files: few at once, and never in the way of what opens a connection. */
    private val files = pool("tern-transfer", TRANSFERS)

    /** PLAN.md 2.8: JSON is read here. */
    val decode: ExecutorService = pool("tern-decode", DECODE_THREADS)

    private val built = lazy {
        check(!isMainThread()) { "the HTTP client is built off the main thread" }
        OkHttpClient.Builder()
            .followRedirects(false).followSslRedirects(false)
            .proxy(Proxy.NO_PROXY)
            .dns(PlainHttp.AwayDns())
            .dispatcher(Dispatcher(SocketThreads()))
            .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
            .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS).readTimeout(READ_SECONDS, TimeUnit.SECONDS)
            .addInterceptor(Guard(identity.userAgent))
            .eventListenerFactory(TimedCalls.factory)
            .socketFactory(counting)
            .build()
    }
    private val counting = CountingSockets()
    private val secure: OkHttpClient by built

    /** HTTP/1.1, as a socket's upgrade is: what goes by it leaves a connection the socket can take over. */
    private val secureSockets: OkHttpClient by lazy { secure.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build() }
    private val plainSockets: OkHttpClient by lazy { plain.newBuilder().protocols(listOf(Protocol.HTTP_1_1)).build() }

    /** Shares the threads and connections of [secure]; its names may only lead to local addresses. */
    private val plain: OkHttpClient by lazy {
        secure.newBuilder().connectionSpecs(listOf(ConnectionSpec.CLEARTEXT)).dns(PlainHttp.LocalOnlyDns()).build()
    }

    /** Throws for an address that must not be spoken to. */
    fun client(url: HttpUrl): OkHttpClient {
        if (!PlainHttp.allows(url)) throw ConnectFailure("address", null, "host_not_allowed", "plain_http")
        return if (url.isHttps) secure else plain
    }

    /** With no connection of before: one that a network dropped without a word takes requests and never answers. */
    private val freshPool by lazy { ConnectionPool(2, IDLE_SECONDS, TimeUnit.SECONDS) }

    fun freshCall(request: Request, timeoutMillis: Long): Call =
        client(request.url).newBuilder().connectionPool(freshPool).build().newCall(request).apply { timeout().timeout(timeoutMillis, TimeUnit.MILLISECONDS) }

    fun call(request: Request, timeoutMillis: Long): Call = client(request.url).newCall(request).apply { timeout().timeout(timeoutMillis, TimeUnit.MILLISECONDS) }

    /** For a machine's RPC socket, and for the ticket that opens it. */
    fun socketClient(url: HttpUrl): OkHttpClient {
        client(url)
        return if (url.isHttps) secureSockets else plainSockets
    }

    fun socketCall(request: Request, timeoutMillis: Long): Call = socketClient(request.url).newCall(request).apply { timeout().timeout(timeoutMillis, TimeUnit.MILLISECONDS) }

    /**
     * For a client besides this one that may share its connections: the same names, sockets and pool, so a request to a
     * machine reuses the connection the engine has open there (2026-12-02: the account's token call paid its own TLS).
     */
    fun sharing(): OkHttpClient.Builder = secure.newBuilder()

    /** For clients besides this one: no name leads to this device. */
    val dns: Dns get() = PlainHttp.AwayDns()

    /** Connections of the old network are not worth a try. */
    fun networkChanged() {
        if (!built.isInitialized()) return
        isMoved.set(true)
        io(::settle)
    }

    private val isMoved = AtomicBoolean()

    /** What goes out at once after a change of network must not take one of them either. Not on the main thread. */
    internal fun settle() {
        if (isMoved.getAndSet(false)) dropIdle()
    }

    /** Closes the connections nothing goes over now. Not on the main thread. */
    fun dropIdle() {
        if (built.isInitialized()) secure.connectionPool.evictAll()
    }

    /** By host and port, when it last answered. */
    private val answered = ConcurrentHashMap<String, Long>()

    internal fun answered(url: HttpUrl) {
        answered["${url.host}:${url.port}"] = System.nanoTime()
    }

    /**
     * It has not answered for a while, and connections of then are still kept: OkHttp does so for five minutes and does not
     * notice when the network drops one without a word (T3 liveFetch.ts, 10004e982c).
     */
    internal fun isQuiet(url: HttpUrl): Boolean = answered["${url.host}:${url.port}"]?.let { System.nanoTime() - it > quietMillis * 1_000_000 } == true && secure.connectionPool.idleConnectionCount() > 0

    /** Tests make it short. */
    internal var quietMillis = 20_000L

    /** False when the engine is closed. */
    fun io(task: () -> Unit): Boolean = try {
        io.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    /** False when the engine is closed. */
    internal fun transfer(task: () -> Unit): Boolean = try {
        files.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private fun pool(name: String, threads: Int): ThreadPoolExecutor {
        val count = AtomicInteger()
        return ThreadPoolExecutor(threads, threads, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()) { task ->
            Thread(task, "$name-${count.incrementAndGet()}").apply { isDaemon = true }
        }.apply { allowCoreThreadTimeOut(true) }
    }

    override fun close() {
        io.shutdown()
        files.shutdown()
        decode.shutdown()
        io.awaitTermination(1, TimeUnit.SECONDS)
        if (!built.isInitialized()) return
        secure.dispatcher.cancelAll()
        secure.dispatcher.executorService.shutdown()
        secure.connectionPool.evictAll()
    }

    /** Again at the last moment: whatever made the request, it does not go out in the clear to the open network. */
    private class Guard(private val userAgent: String) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
            if (!PlainHttp.allows(chain.request().url)) throw IOException("plain HTTP is not allowed to this address")
            val silence = chain.request().tag(MachineHttp.Silence::class.java)
            val patient = if (silence == null) chain else chain.withReadTimeout(silence.read, TimeUnit.SECONDS).withWriteTimeout(silence.write, TimeUnit.SECONDS)
            return patient.proceed(chain.request().newBuilder().header("user-agent", userAgent).build())
        }
    }

    internal companion object {
        private const val IO_THREADS = 32
        private const val DECODE_THREADS = 2
        private const val TRANSFERS = 4
        private const val IDLE_SECONDS = 5L
        private const val CONNECT_SECONDS = 10L
        const val READ_SECONDS = 20L
    }
}

/** A body OkHttp must not send a second time by itself, whatever the answer was: a code or a token is spent once. */
internal class OnceBody(private val bytes: ByteArray, private val type: MediaType?) : RequestBody() {
    override fun contentType() = type

    override fun contentLength() = bytes.size.toLong()

    override fun writeTo(sink: BufferedSink) {
        sink.write(bytes)
    }

    override fun isOneShot() = true
}
