package dev.terncode.cli

import dev.terncode.protocol.frame.Envelope
import dev.terncode.protocol.frame.FrameJoiner
import dev.terncode.protocol.frame.ServerFrame
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** Sees every message as it is on the wire, parts included, before joining. */
fun interface WireTap {
    fun frame(direction: Char, text: String)
}

class SocketOptions(
    val autoAck: Boolean = true,
    val pingEveryMs: Long = 10_000,
    /** Offer permessage-deflate, as OkHttp does by default. */
    val offerDeflate: Boolean = true,
)

class Call(val id: String, val onValue: (String) -> Unit) {
    /** Completes with the Exit frame, or fails when the socket ends first. */
    val exit = CompletableDeferred<ServerFrame.Exit>()
    val chunks = AtomicInteger()
}

/** [detail] may hold text from the server: it is for the probes' recordings and never part of the message. */
class SocketClosed(val code: Int, val detail: String) : RuntimeException("socket closed: $code")

/**
 * One RPC socket. Requests are numbered per socket; nothing survives a close.
 * Frame handling runs on OkHttp's reader thread, so values arrive in wire order.
 */
class RpcSocket(private val http: OkHttpClient, private val url: HttpUrl, private val options: SocketOptions, private val tap: WireTap) {
    private val calls = ConcurrentHashMap<String, Call>()
    private val nextId = AtomicInteger()
    private val joiner = FrameJoiner()
    private lateinit var socket: WebSocket
    private var pinger: Thread? = null
    val opened = CompletableDeferred<Response>()
    val closed = CompletableDeferred<SocketClosed>()
    var pongs = 0; private set
    var defects = 0; private set
    var unknownFrames = 0; private set
    var lastFrameAt = 0L; private set

    fun open(): RpcSocket {
        val request = Request.Builder().url(url).header("user-agent", USER_AGENT)
        val client = if (options.offerDeflate) http else http.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().removeHeader("sec-websocket-extensions").build())
        }.build()
        socket = client.newWebSocket(request.build(), Listener())
        return this
    }

    fun call(tag: String, payload: JsonElement, onValue: (String) -> Unit = {}): Call {
        val call = Call(nextId.getAndIncrement().toString(), onValue)
        calls[call.id] = call
        send(buildJsonObject {
            put("_tag", "Request"); put("id", call.id); put("tag", tag); put("payload", payload); put("headers", JsonArray(emptyList()))
        })
        return call
    }

    fun interrupt(call: Call) = control("Interrupt", call.id)

    fun ack(call: Call) = control("Ack", call.id)

    fun ping() = raw("""{"_tag":"Ping"}""")

    fun raw(text: String): Boolean {
        tap.frame('>', text)
        return socket.send(text)
    }

    fun close() {
        pinger?.interrupt()
        socket.close(1000, null)
    }

    private fun control(tag: String, id: String) = send(buildJsonObject { put("_tag", tag); put("requestId", JsonPrimitive(id)) })

    private fun send(element: JsonElement) = raw(element.toString())

    private fun startPings() {
        if (options.pingEveryMs <= 0) return
        pinger = Thread.ofVirtual().start {
            try {
                while (true) { Thread.sleep(options.pingEveryMs); ping() }
            } catch (_: InterruptedException) {
                // close() ends the pings
            }
        }
    }

    private fun receive(message: String) {
        lastFrameAt = System.nanoTime()
        tap.frame('<', message)
        Envelope.read(joiner.accept(message) ?: return, ::take)
    }

    private fun take(frame: ServerFrame) {
        when (frame) {
            is ServerFrame.Chunk -> {
                val call = calls[frame.requestId] ?: return
                call.chunks.incrementAndGet()
                for (i in frame.values.indices) call.onValue(frame.value(i))
                if (options.autoAck) ack(call)
            }
            is ServerFrame.Exit -> calls.remove(frame.requestId)?.exit?.complete(frame)
            is ServerFrame.Defect -> defects++
            ServerFrame.Pong -> pongs++
            is ServerFrame.Unknown -> unknownFrames++
        }
    }

    private fun finish(code: Int, reason: String) {
        pinger?.interrupt()
        val failure = SocketClosed(code, reason)
        closed.complete(failure)
        opened.completeExceptionally(failure)
        calls.values.forEach { it.exit.completeExceptionally(failure) }
        calls.clear()
    }

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            lastFrameAt = System.nanoTime()
            opened.complete(response)
            startPings()
        }
        override fun onMessage(webSocket: WebSocket, text: String) = receive(text)
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            finish(code, reason)
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
            finish(response?.code ?: -1, "${t.javaClass.simpleName}: ${t.message} ${response?.peekBody(300)?.string().orEmpty()}")
    }
}

fun OkHttpClient.shutdown() {
    dispatcher.executorService.shutdown()
    dispatcher.executorService.awaitTermination(2, TimeUnit.SECONDS)
    connectionPool.evictAll()
}
