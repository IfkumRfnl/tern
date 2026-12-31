package dev.terncode.net

import dev.terncode.connect.ConnectFailure
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A connection that a network dropped without a word takes requests and never answers. */
class QuietLineTest {
    /** Keeps its connections open. One that is [dead] still reads and says nothing. */
    private class Keeper : AutoCloseable {
        private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val sockets = CopyOnWriteArrayList<Socket>()
        val dead = CopyOnWriteArrayList<Socket>()

        /** Of each request that came in: which connection, and its proof. */
        val seen = CopyOnWriteArrayList<Pair<Int, String>>()
        val url = "http://127.0.0.1:${listener.localPort}/x"

        init {
            Thread.ofVirtual().start { while (!listener.isClosed) runCatching { listener.accept() }.onSuccess { s -> sockets += s; Thread.ofVirtual().start { runCatching { serve(s) } } } }
        }

        private fun serve(socket: Socket) {
            val input = socket.getInputStream().bufferedReader()
            while (true) {
                val head = generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList().ifEmpty { return }
                repeat(head.firstOrNull { it.startsWith("content-length", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0) { input.read() }
                seen += sockets.indexOf(socket) to head.firstOrNull { it.startsWith("dpop", true) }.orEmpty().substringAfter(": ")
                if (socket !in dead) socket.getOutputStream().write("HTTP/1.1 200 OK\r\ncontent-length: 2\r\n\r\nok".toByteArray())
            }
        }

        override fun close() {
            listener.close()
            sockets.forEach { it.close() }
        }
    }

    private val keeper = Keeper()
    private val engine = NetEngine(ClientIdentity("TernCode test", "test", "tern-0"))
    private val http = MachineHttp(engine)
    private var proofs = 0

    @AfterEach
    fun close() {
        engine.close()
        keeper.close()
    }

    private fun request() = Request.Builder().url(keeper.url).header("dpop", "proof-${++proofs}").build()

    private fun get(limits: MachineHttp.Limits = MachineHttp.SMALL) = http.send("x", request(), limits, null, again = ::request)

    private fun quiet() {
        get()
        engine.quietMillis = 50
        Thread.sleep(100)
    }

    @Test
    fun `reading goes on over a new connection, with a proof of its own`() {
        quiet()
        keeper.dead += keeper.sockets.single()
        val from = System.nanoTime()
        assertTrue(get().isOk)
        assertTrue(System.nanoTime() - from < 6_000_000_000, "not the twenty seconds of a dead one")
        assertEquals(listOf(0 to "proof-1", 0 to "proof-2", 1 to "proof-3"), keeper.seen.toList())
    }

    @Test
    fun `a connection that lives is kept`() {
        quiet()
        assertTrue(get().isOk)
        assertEquals(1, keeper.sockets.size)
    }

    @Test
    fun `what is not sent twice goes over a new one at once`() {
        quiet()
        keeper.dead += keeper.sockets.single()
        assertTrue(http.send("x", request().newBuilder().post("a".toRequestBody()).build(), MachineHttp.SMALL, null).isOk)
        assertEquals(listOf(0, 1), keeper.seen.map { it.first })
    }

    @Test
    fun `while a machine answers nothing is tried twice`() {
        get()
        keeper.dead += keeper.sockets.single()
        assertThrows(ConnectFailure::class.java) { get(MachineHttp.Limits(1_000, 100)) }
        assertEquals(2, keeper.seen.size)
    }
}
