package dev.terncode.feature.browser

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.MachineSocket
import dev.terncode.calls.SideEvents
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking

/** Why a page could not be reached. */
enum class TunnelTrouble { Machine, Port, Off }

/**
 * The machine's own localhost for a page on this phone: a SOCKS listener on the phone, and one socket to the machine for each
 * connection. Other apps of the phone can see the listener: it carries only to the ports in [ports], and only while [isOpen]. [unasked]: somebody wanted another port, such as a page its socket.
 */
class Tunnel(private val calls: MachineCalls, private val unasked: (Int) -> Unit = {}, private val trouble: (Int, TunnelTrouble) -> Unit) : AutoCloseable {
    private val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
    private val open = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())

    /** What the page asked for. */
    val ports: MutableSet<Int> = Collections.newSetFromMap(ConcurrentHashMap())

    /** The page in front is one of the machine's own. */
    @Volatile
    var isOpen = false
    val port: Int get() = server.localPort

    init {
        thread(name = "tern-tunnel", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                if (open.size >= MOST) {
                    socket.close()
                    continue
                }
                open += socket
                thread(name = "tern-tunnel-one", isDaemon = true) {
                    try {
                        serve(socket)
                    } catch (_: IOException) {
                        // It is over.
                    } finally {
                        open -= socket
                        runCatching { socket.close() }
                    }
                }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = HANDSHAKE
        val input = DataInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        if (input.read() != 5) return
        input.skipBytes(input.readUnsignedByte())
        out.write(byteArrayOf(5, 0))
        if (input.read() != 5 || input.read() != 1) return
        input.read()
        val host = when (input.read()) {
            1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress.orEmpty()
            3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.US_ASCII)
            4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).let { if (it.isLoopbackAddress) "localhost" else "" }
            else -> return
        }
        val port = input.readUnsignedShort()
        if (isLocal(host) && isOpen && port !in ports) unasked(port)
        if (!isLocal(host) || !isOpen || port !in ports) return out.write(answer(2))
        carry(socket, input, out, port)
    }

    private fun carry(socket: Socket, input: DataInputStream, out: OutputStream, port: Int) {
        val ready = CountDownLatch(1)
        var refused: TunnelTrouble? = null
        val machine = runBlocking {
            calls.socket("/api/preview/tunnel", mapOf("port" to port.toString()), object : SideEvents {
                override fun opened() {
                    runCatching { out.write(answer(0)) }
                    ready.countDown()
                }

                override fun bytes(bytes: ByteArray) {
                    try {
                        out.write(bytes)
                    } catch (_: IOException) {
                        runCatching { socket.close() }
                    }
                }

                override fun closed(code: Int, reason: String, status: Int, headers: Map<String, String>) {
                    if (ready.count > 0) refused = if ("x-t3-tunnel-port-refused" in headers) TunnelTrouble.Port else if ("x-t3-tunnel-disabled" in headers) TunnelTrouble.Off else TunnelTrouble.Machine
                    ready.countDown()
                    runCatching { socket.close() }
                }
            })
        }
        if (machine == null) refused = TunnelTrouble.Machine
        else if (!ready.await(CONNECT, TimeUnit.MILLISECONDS)) refused = TunnelTrouble.Machine
        refused?.let {
            machine?.close()
            trouble(port, it)
            runCatching { out.write(answer(if (it == TunnelTrouble.Port) 5 else 3)) }
            return
        }
        pump(socket, input, machine ?: return)
    }

    private fun pump(socket: Socket, input: DataInputStream, machine: MachineSocket) {
        socket.soTimeout = 0
        val buffer = ByteArray(32_768)
        try {
            while (true) {
                val n = input.read(buffer)
                if (n < 0 || !machine.send(buffer, 0, n)) break
                while (machine.queued > QUEUE && !socket.isClosed) Thread.sleep(5)
            }
        } finally {
            machine.close()
        }
    }

    private fun answer(code: Int) = byteArrayOf(5, code.toByte(), 0, 1, 127, 0, 0, 1, 0, 0)

    override fun close() {
        runCatching { server.close() }
        open.forEach { runCatching { it.close() } }
    }

    companion object {
        private const val MOST = 64
        private const val HANDSHAKE = 10_000
        private const val CONNECT = 12_000L
        private const val QUEUE = 1L shl 20

        /**
         * [address] when it is one of the machine's own pages, else null. A server that says it listens everywhere
         * (`0.0.0.0`, `[::]`) is reached as `localhost`, as T3 has it.
         */
        fun localOf(address: String): String? {
            val u = runCatching { java.net.URI(address) }.getOrNull() ?: return null
            if (u.scheme?.lowercase() !in WEB) return null
            val host = u.host?.lowercase() ?: return null
            if (isLocal(host)) return address
            if (host !in EVERYWHERE) return null
            val at = address.indexOf(u.host, address.indexOf("//"))
            return address.replaceRange(at, at + host.length, "localhost")
        }

        private val WEB = setOf("http", "https")
        private val EVERYWHERE = setOf("0.0.0.0", "[::]", "[0:0:0:0:0:0:0:0]")

        fun isLocal(host: String) = host == "localhost" || host.endsWith(".localhost") || host == "127.0.0.1" || host == "[::1]" || host == "::1"
    }
}
