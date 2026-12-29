package dev.terncode.connect.fake

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

class Seen(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String) {
    val form: Map<String, String> get() = params(body)
    fun header(name: String) = headers[name.lowercase()]

    companion object {
        fun params(text: String): Map<String, String> = text.split('&').filter { '=' in it }
            .associate { p -> p.split('=', limit = 2).map { URLDecoder.decode(it, Charsets.UTF_8) }.let { it[0] to it[1] } }
    }
}

/**
 * [lost]: the server has done its work, and the connection ends before a byte of the answer arrives.
 * [announces]: the size the answer claims to have, when that is not the size of [body].
 */
class Answer(val status: Int, val body: String, val headers: Map<String, String> = emptyMap(), val lost: Boolean = false, val announces: Long? = null, val socket: ((String) -> List<String>)? = null) {
    fun lost() = Answer(status, body, headers, lost = true)
}

/** A tiny HTTP/1.1 and WebSocket server on 127.0.0.1, one request per connection. For tests only. */
open class MiniServer : AutoCloseable {
    private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int = listener.localPort
    val origin = "http://127.0.0.1:$port"
    val seen = CopyOnWriteArrayList<Seen>()

    /** How far this server's clock is from the real one. */
    var clockOffsetSeconds = 0L
    var handler: (Seen) -> Answer = { Answer(404, "{}") }

    /** Asked after the work is done; true loses the answer. */
    var loses: (Seen) -> Boolean = { false }

    init {
        Thread.ofVirtual().start {
            while (!listener.isClosed) runCatching { listener.accept() }.onSuccess { s -> Thread.ofVirtual().start { s.use(::serve) } }
        }
    }

    fun now(): Long = Instant.now().epochSecond + clockOffsetSeconds

    fun count(path: String) = seen.count { it.path == path }

    override fun close() = listener.close()

    private fun serve(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val request = read(input) ?: return
        seen.add(request)
        val answer = runCatching { handler(request) }.getOrElse { Answer(500, """{"code":"fake_failed"}""") }.let { if (loses(request)) it.lost() else it }
        if (answer.lost) return
        val out = socket.getOutputStream()
        if (answer.socket != null) return talk(request, DataInputStream(input), out, answer.socket)
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochSecond(now()).atOffset(ZoneOffset.UTC))
        val bytes = answer.body.toByteArray()
        val head = StringBuilder("HTTP/1.1 ${answer.status} X\r\ndate: $date\r\ncontent-type: application/json\r\nconnection: close\r\ncontent-length: ${answer.announces ?: bytes.size}\r\n")
        answer.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
        out.write("$head\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun read(input: InputStream): Seen? {
        val (method, target) = line(input)?.split(' ')?.takeIf { it.size == 3 } ?: return null
        val headers = HashMap<String, String>()
        while (true) {
            val l = line(input)?.ifEmpty { null } ?: break
            headers[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim()
        }
        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0)
        return Seen(method, target.substringBefore('?'), Seen.params(target.substringAfter('?', "")), headers, String(body))
    }

    private fun line(input: InputStream): String? {
        val out = StringBuilder()
        while (true) {
            when (val c = input.read()) {
                -1 -> return if (out.isEmpty()) null else out.toString()
                '\n'.code -> return out.toString().trimEnd('\r')
                else -> out.append(c.toChar())
            }
        }
    }

    private fun talk(request: Seen, input: DataInputStream, out: OutputStream, reply: (String) -> List<String>) {
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
            .digest("${request.header("sec-websocket-key")}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray()))
        out.write("HTTP/1.1 101 X\r\nupgrade: websocket\r\nconnection: Upgrade\r\nsec-websocket-accept: $accept\r\n\r\n".toByteArray())
        out.flush()
        while (true) {
            val text = runCatching { frame(input) }.getOrNull() ?: return
            for (message in reply(text)) send(out, message.toByteArray())
        }
    }

    /** One masked text frame, or null when the client closes. */
    private fun frame(input: DataInputStream): String? {
        val opcode = input.readUnsignedByte() and 0x0f
        var size = (input.readUnsignedByte() and 0x7f).toLong()
        if (size == 126L) size = input.readUnsignedShort().toLong() else if (size == 127L) size = input.readLong()
        val mask = input.readNBytes(4)
        val data = input.readNBytes(size.toInt())
        for (i in data.indices) data[i] = (data[i].toInt() xor mask[i % 4].toInt()).toByte()
        return if (opcode == 1) String(data) else null
    }

    private fun send(out: OutputStream, data: ByteArray) {
        val head = if (data.size < 126) byteArrayOf(0x81.toByte(), data.size.toByte())
        else byteArrayOf(0x81.toByte(), 126, (data.size shr 8).toByte(), data.size.toByte())
        out.write(head + data)
        out.flush()
    }
}
