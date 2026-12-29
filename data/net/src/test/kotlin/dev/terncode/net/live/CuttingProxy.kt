package dev.terncode.net.live

import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** A TCP relay on loopback that can end its connections at any byte, in either direction, or swallow them. */
class CuttingProxy(private val targetPort: Int) : AutoCloseable {
    private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val pairs = ConcurrentHashMap.newKeySet<Pair>()
    val port: Int = listener.localPort
    val cuts = AtomicInteger()

    /** How many bytes may still pass before everything is cut; negative: any number. */
    private val toServer = AtomicLong(-1)
    private val toClient = AtomicLong(-1)

    @Volatile
    var refuses = false

    /** Connections stay open and nothing passes: a network that went away without saying so. */
    @Volatile
    var isBlackHole = false

    private class Pair(val client: Socket, val server: Socket) {
        fun close() {
            // A reset, as a network that goes away: what was not read is lost.
            for (s in listOf(client, server)) runCatching { s.setSoLinger(true, 0); s.close() }
        }
    }

    init {
        Thread.ofVirtual().start {
            while (!listener.isClosed) runCatching { accept(listener.accept()) }
        }
    }

    private fun accept(client: Socket) {
        if (refuses) return client.close()
        val server = Socket()
        val pair = Pair(client, server)
        try {
            server.connect(InetSocketAddress("127.0.0.1", targetPort), 2_000)
        } catch (_: java.io.IOException) {
            return pair.close()
        }
        client.tcpNoDelay = true
        server.tcpNoDelay = true
        pairs += pair
        Thread.ofVirtual().start { pump(pair, client.getInputStream(), server.getOutputStream(), toServer) }
        Thread.ofVirtual().start { pump(pair, server.getInputStream(), client.getOutputStream(), toClient) }
    }

    private fun pump(pair: Pair, from: InputStream, to: OutputStream, left: AtomicLong) {
        val buffer = ByteArray(8 * 1024)
        runCatching {
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                while (isBlackHole && pair in pairs) Thread.sleep(5)
                val may = left.get()
                if (may in 0 until n.toLong()) {
                    to.write(buffer, 0, may.toInt())
                    to.flush()
                    cut()
                    return
                }
                if (may >= 0) left.addAndGet(-n.toLong())
                to.write(buffer, 0, n)
                to.flush()
            }
        }
        pairs -= pair
        pair.close()
    }

    fun cut() {
        toServer.set(-1)
        toClient.set(-1)
        cuts.incrementAndGet()
        for (pair in pairs.toList()) {
            pairs -= pair
            pair.close()
        }
    }

    /** Cuts everything after this many more bytes. */
    fun cutAfter(bytesToServer: Long? = null, bytesToClient: Long? = null) {
        toServer.set(bytesToServer ?: -1)
        toClient.set(bytesToClient ?: -1)
    }

    fun disarm() = cutAfter()

    override fun close() {
        listener.close()
        for (pair in pairs) pair.close()
    }
}
