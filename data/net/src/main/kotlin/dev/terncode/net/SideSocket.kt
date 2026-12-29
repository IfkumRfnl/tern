package dev.terncode.net

import dev.terncode.calls.MachineSocket
import dev.terncode.calls.SideEvents
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** A socket beside the machine's own: a stream of pictures, a tunnel. */
internal class SideSocket(private val events: SideEvents) : WebSocketListener(), MachineSocket {
    private lateinit var socket: WebSocket
    private val isOver = AtomicBoolean()

    fun open(client: OkHttpClient, url: HttpUrl): SideSocket {
        socket = client.newWebSocket(Request.Builder().url(url).build(), this)
        return this
    }

    override fun send(text: String): Boolean = socket.send(text)

    override fun send(bytes: ByteArray, from: Int, count: Int): Boolean = socket.send(bytes.toByteString(from, count))

    override val queued: Long get() = socket.queueSize()

    override fun close() {
        if (!socket.close(NORMAL, null)) socket.cancel()
    }

    override fun onOpen(webSocket: WebSocket, response: Response) = events.opened()

    override fun onMessage(webSocket: WebSocket, text: String) = events.text(text)

    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = events.bytes(bytes.toByteArray())

    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(NORMAL, null)
        over(code, reason, 0, emptyMap())
    }

    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = over(code, reason, 0, emptyMap())

    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
        over(ABNORMAL, "", response?.code ?: 0, response?.headers?.associate { (name, value) -> name.lowercase() to value }.orEmpty())

    private fun over(code: Int, reason: String, status: Int, headers: Map<String, String>) {
        if (isOver.compareAndSet(false, true)) events.closed(code, reason, status, headers)
    }

    private companion object {
        const val NORMAL = 1000
        const val ABNORMAL = 1006
    }
}
