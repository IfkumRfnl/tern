package dev.terncode.net

import dev.terncode.connect.base64UrlDecode
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class Asked(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: String) {
    val form: Map<String, String> get() = params(body)
    val proof: JsonObject? get() = (headers["dpop"] ?: query["dpop"])?.let { String(base64UrlDecode(it.split('.')[1])) }?.let { Json.parseToJsonElement(it).jsonObject }

    companion object {
        fun params(text: String): Map<String, String> = text.split('&').filter { '=' in it }.associate { p -> p.split('=', limit = 2).map { URLDecoder.decode(it, Charsets.UTF_8) }.let { it[0] to it[1] } }
    }
}

/** [silent]: the work is done and no answer comes. */
class Told(val status: Int, val body: String = "{}", val headers: Map<String, String> = emptyMap(), val silent: Boolean = false, val gzip: Boolean = false)

/** One open socket, from the server's side. */
class Peer(private val socket: Socket, private val out: OutputStream) {
    val received = CopyOnWriteArrayList<String>()
    val frames: List<JsonObject> get() = received.map { Json.parseToJsonElement(it).jsonObject }

    @Volatile
    var isClosed = false

    @Synchronized
    fun write(bytes: ByteArray) {
        out.write(bytes)
        out.flush()
    }

    @Synchronized
    fun send(text: String) {
        val bytes = text.toByteArray()
        val head = ByteArrayOutputStream()
        head.write(0x81)
        when {
            bytes.size < 126 -> head.write(bytes.size)
            bytes.size < 65_536 -> { head.write(126); head.write(bytes.size shr 8); head.write(bytes.size) }
            else -> { head.write(127); for (shift in 56 downTo 0 step 8) head.write((bytes.size.toLong() shr shift).toInt()) }
        }
        out.write(head.toByteArray() + bytes)
        out.flush()
    }

    fun drop() = socket.close()

    fun count(tag: String) = frames.count { it["_tag"]?.jsonPrimitive?.content == tag }

    fun request(method: String): JsonObject? = frames.lastOrNull { it["tag"]?.jsonPrimitive?.content == method }

    fun idOf(method: String): String? = request(method)?.getValue("id")?.jsonPrimitive?.content
}

/** An HTTP/1.1 and WebSocket server on 127.0.0.1, one request per connection. */
class FakeMachine : AutoCloseable {
    private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int = listener.localPort
    val base = "http://127.0.0.1:$port/"
    val asked = CopyOnWriteArrayList<Asked>()
    val peers = CopyOnWriteArrayList<Peer>()
    var clockOffset = 0L
    var handler: (Asked) -> Told = { Told(404) }

    /** Null: the upgrade is refused with this status. */
    var refuseSocket: Int? = null

    /** An upgrade it does not know the sender of is refused with 401. */
    var admits: (Asked) -> Boolean = { true }

    /** What it negotiates; null for nothing. */
    var extensions: String? = null
    var onText: (Peer, String) -> Unit = { _, _ -> }

    init {
        Thread.ofVirtual().start {
            while (!listener.isClosed) runCatching { listener.accept() }.onSuccess { s -> Thread.ofVirtual().start { s.use { runCatching { serve(it) } } } }
        }
    }

    fun count(path: String) = asked.count { it.path == path }

    override fun close() {
        listener.close()
        peers.forEach { runCatching { it.drop() } }
    }

    private fun serve(socket: Socket) {
        val input = BufferedInputStream(socket.getInputStream())
        val request = read(input) ?: return
        val out = socket.getOutputStream()
        val upgrade = request.headers["upgrade"] != null
        asked += request
        val refusal = refuseSocket ?: if (upgrade && !admits(request)) 401 else null
        if (upgrade && refusal == null) return talk(request, socket, DataInputStream(input), out)
        val told = if (upgrade) Told(checkNotNull(refusal)) else handler(request)
        if (told.silent) return
        val bytes = told.body.toByteArray().let { if (told.gzip) ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { g -> g.write(it) } }.toByteArray() else it }
        val date = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.ofEpochSecond(Instant.now().epochSecond + clockOffset).atOffset(ZoneOffset.UTC))
        val head = StringBuilder("HTTP/1.1 ${told.status} X\r\ndate: $date\r\nconnection: close\r\ncontent-length: ${bytes.size}\r\n")
        if (told.gzip) head.append("content-encoding: gzip\r\n")
        told.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
        out.write("$head\r\n".toByteArray() + bytes)
        out.flush()
    }

    private fun read(input: InputStream): Asked? {
        val (method, target) = line(input)?.split(' ')?.takeIf { it.size == 3 } ?: return null
        val headers = HashMap<String, String>()
        while (true) {
            val l = line(input)?.ifEmpty { null } ?: break
            headers[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim()
        }
        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0)
        return Asked(method, target.substringBefore('?'), Asked.params(target.substringAfter('?', "")), headers, String(body))
    }

    private fun line(input: InputStream): String? {
        val out = StringBuilder()
        while (true) when (val c = input.read()) {
            -1 -> return if (out.isEmpty()) null else out.toString()
            '\n'.code -> return out.toString().trimEnd('\r')
            else -> out.append(c.toChar())
        }
    }

    private fun talk(request: Asked, socket: Socket, input: DataInputStream, out: OutputStream) {
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest("${request.headers["sec-websocket-key"]}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray()))
        out.write("HTTP/1.1 101 X\r\nupgrade: websocket\r\nconnection: Upgrade\r\nsec-websocket-accept: $accept\r\n${extensions?.let { "sec-websocket-extensions: $it\r\n" }.orEmpty()}\r\n".toByteArray())
        out.flush()
        val peer = Peer(socket, out).also { peers += it }
        try {
            while (true) {
                val text = frame(input) ?: return
                peer.received += text
                onText(peer, text)
            }
        } catch (_: java.io.IOException) {
            // the client is gone
        } finally {
            peer.isClosed = true
        }
    }

    private fun frame(input: DataInputStream): String? {
        val op = input.readUnsignedByte() and 0x0f
        var length = (input.readUnsignedByte() and 0x7f).toLong()
        if (length == 126L) length = input.readUnsignedShort().toLong() else if (length == 127L) length = input.readLong()
        val mask = ByteArray(4).also(input::readFully)
        val bytes = ByteArray(length.toInt()).also(input::readFully)
        for (i in bytes.indices) bytes[i] = (bytes[i].toInt() xor mask[i % 4].toInt()).toByte()
        return if (op == 8) null else String(bytes)
    }

    companion object {
        /** Whether the proof of [request] is signed by the key it names, as RFC 9449 has it. Null when there is none. */
        fun signedBy(request: Asked): String? {
            val (head, payload, signature) = (request.headers["dpop"] ?: request.query["dpop"] ?: return null).split('.')
            val jwk = Json.parseToJsonElement(String(base64UrlDecode(head))).jsonObject.getValue("jwk").jsonObject
            fun number(name: String) = BigInteger(1, base64UrlDecode(jwk.getValue(name).jsonPrimitive.content))
            val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
            val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(number("x"), number("y")), curve))
            val valid = Signature.getInstance("SHA256withECDSAinP1363Format").run {
                initVerify(key)
                update("$head.$payload".toByteArray())
                verify(base64UrlDecode(signature))
            }
            return if (valid) jwk.getValue("x").jsonPrimitive.content else null
        }
    }
}
