package dev.terncode.net

import dev.terncode.connect.SoftwareProofKey
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.HistoryView
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.Machine
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SocketTicket
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.ThreadLoad
import dev.terncode.testing.net.WireFrames
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** T-0104e 4: what a machine that is broken or means harm can do to the process. Everything on loopback, at ports the system gives. */
class HostileTest {
    private val rig = LinkRig()

    /** Threads that were ended by what nobody caught: on a phone that is the end of the app. */
    private val ended = CopyOnWriteArrayList<String>()
    private val before: Thread.UncaughtExceptionHandler? = Thread.getDefaultUncaughtExceptionHandler()

    init { Thread.setDefaultUncaughtExceptionHandler { thread, e -> ended += "${thread.name}: ${e.javaClass.simpleName}" } }

    @AfterEach
    fun close() {
        Thread.setDefaultUncaughtExceptionHandler(before)
        rig.close()
    }

    // Sizes

    @Test
    fun `the limits are those of the contract`() {
        assertEquals(14 * 1024 * 1024, RpcSocket.MAX_MESSAGE)
        assertTrue(listOf(MachineHttp.SMALL, MachineHttp.WINDOW, MachineHttp.SHELL).all { it.bytes <= 16L shl 20 })
    }

    private fun shell(size: Int) = """{"schemaVersion":2,"snapshotSequence":1,"threads":[],"archivedThreads":[],"projects":[],"x":"${"y".repeat(size)}"}"""

    private fun ask(): ShellLoad = rig.answer { done -> rig.link.http.shell(ShellRequest(false, false, null), done) }

    @Test
    fun `a body above 16 MiB has failed, also when it is small on the wire`() {
        rig.on { rig.link.use(rig.route) }
        for (gzip in listOf(false, true)) {
            rig.handler = { Told(200, shell(15 shl 20), gzip = gzip) }
            assertTrue(ask() is ShellLoad.Present, "15 MiB, gzip $gzip")
            rig.handler = { Told(200, shell((16 shl 20) + 1), gzip = gzip) }
            assertTrue(ask() is ShellLoad.Failed, "16 MiB and more, gzip $gzip")
        }
    }

    // Out of memory

    private fun raw(taken: (String) -> Unit = {}): Pair<RpcSocket, CopyOnWriteArrayList<String>> {
        val events = CopyOnWriteArrayList<String>()
        val url = "${rig.machine.base}ws".toHttpUrl()
        val told = object : SocketEvents {
            override fun opened() { events += "opened" }

            override fun closed() { events += "closed" }
        }
        val socket = RpcSocket(rig.engine.decode, rig.sync, told, taken = taken).open(rig.engine.client(url), url)
        rig.until("opened") { events.isNotEmpty() }
        return socket to events
    }

    @Test
    fun `no memory for a message is a closed socket`() {
        val (_, events) = raw { throw OutOfMemoryError("a message") }
        rig.peer().send("""{"_tag":"Pong"}""")
        rig.until("closed") { "closed" in events }
        rig.settle()
        assertEquals(listOf("opened", "closed"), events.toList())
        assertTrue(ended.isEmpty(), "$ended")
    }

    /** A megabyte on the wire, a gigabyte inflated: OkHttp inflates a message before anybody sees it. */
    @Test
    @Timeout(90)
    fun `no memory for a message that is inflated is a closed socket`() {
        rig.machine.extensions = "permessage-deflate; server_no_context_takeover; client_no_context_takeover"
        val (_, events) = raw()
        val bomb = bomb(megabytes = 1_024)
        assertTrue(bomb.size < 8 shl 20, "${bomb.size}")
        runCatching { rig.peer().write(WireFrames.text(bomb, isCompressed = true)) }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while ("closed" !in events && System.nanoTime() < end) Thread.sleep(20)
        assertEquals(listOf("opened", "closed"), events.toList())
        assertTrue(ended.isEmpty(), "$ended")
        // The process goes on.
        rig.machine.extensions = null
        val (_, next) = raw()
        assertEquals(listOf("opened"), next.toList())
    }

    private fun bomb(megabytes: Int): ByteArray {
        val deflater = Deflater(9, true)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(65_536)
        val part = ByteArray(1 shl 20) { 'x'.code.toByte() }
        repeat(megabytes) {
            deflater.setInput(part)
            while (!deflater.needsInput()) out.write(buffer, 0, deflater.deflate(buffer))
        }
        while (true) {
            val count = deflater.deflate(buffer, 0, buffer.size, Deflater.SYNC_FLUSH)
            out.write(buffer, 0, count)
            if (count < buffer.size) break
        }
        deflater.end()
        return out.toByteArray().dropLast(4).toByteArray()
    }

    @Test
    fun `no memory for a value is a stream that failed`() {
        val other = Collected<String>()
        val raw = raw().first
        rig.on { raw.stream<String>(Flags.SHELL, "{}", { throw OutOfMemoryError("a value") }, other) }
        rig.until("a request") { rig.peer().request(Flags.SHELL) != null }
        rig.peer().send("""{"_tag":"Chunk","requestId":"${rig.peer().idOf(Flags.SHELL)}","values":[1]}""")
        rig.until("it failed") { other.failures.isNotEmpty() }
        assertEquals(listOf<StreamFailure>(StreamFailure.Unreadable), other.failures.toList())
        assertTrue(ended.isEmpty(), "$ended")
    }

    @Test
    fun `no memory for an answer is an answer that could not be had`() {
        rig.on { rig.link.use(rig.route) }
        val empty = object : TokenShelf {
            override fun read(environmentId: String): String? = throw OutOfMemoryError("an answer")

            override fun write(environmentId: String, token: String) = Unit

            override fun delete(environmentId: String) = Unit
        }
        val link = NetLink("env-1", rig.engine, rig.sync, empty, SoftwareProofKey.generate(), rig.sync)
        assertTrue(rig.answer<LinkAnswer<SocketTicket>> { done -> link.authorize(rig.route, done) } is LinkAnswer.Failed)
        rig.on { link.use(rig.route) }
        assertTrue(rig.answer<ShellLoad> { done -> link.http.shell(ShellRequest(false, false, null), done) } is ShellLoad.Failed)
        assertTrue(rig.answer<ThreadLoad> { done -> link.http.thread("t", done) } is ThreadLoad.Unavailable)
        assertTrue(rig.answer<HistoryLoad> { done -> link.http.history(HistoryRequest("t", "c", null, HistoryView.Full), done) } is HistoryLoad.Failed)
        assertTrue(ended.isEmpty(), "$ended")
    }

    @Test
    fun `an answer that is nested without end is nobody`() {
        rig.handler = { Told(200, "[".repeat(900_000)) }
        val answer = rig.answer<LinkAnswer<Machine>> { done -> rig.link.describe(rig.route, done) }
        assertTrue(answer is LinkAnswer.Failed)
        assertTrue(ended.isEmpty(), "$ended")
    }

    // A message without end

    /** The first piece of a message and then more of it. */
    private fun endless(events: List<String>, of: Int): Int {
        val piece = ByteArray(1 shl 20) { 'x'.code.toByte() }
        rig.peer().write(WireFrames.text(piece, isLast = false))
        for (count in 2..of) {
            if ("closed" in events) return count
            runCatching { rig.peer().write(WireFrames.text(piece, isFirst = false, isLast = false)) }.onFailure { return count }
        }
        return of
    }

    @Test
    fun `32 MiB without a message end the socket`() {
        val (_, events) = raw()
        endless(events, 64)
        rig.until("closed") { "closed" in events }
        assertTrue(ended.isEmpty(), "$ended")
    }

    @Test
    fun `many messages are no message without end`() {
        val taken = CopyOnWriteArrayList<Int>()
        val (_, events) = raw { taken += it.length }
        val text = """{"_tag":"New","x":"${"y".repeat(4 shl 20)}"}"""
        repeat(20) { rig.peer().send(text) }
        rig.until("all of them") { taken.size == 20 || "closed" in events }
        assertFalse("closed" in events)
    }

    @Test
    fun `control frames are no message`() {
        val (_, events) = raw()
        val piece = ByteArray(1 shl 20) { 'x'.code.toByte() }
        rig.peer().write(WireFrames.text(piece, isLast = false))
        for (n in 2..64) {
            if ("closed" in events) break
            // A pong that nobody asked for, and more of the message.
            runCatching { rig.peer().write(byteArrayOf(0x8a.toByte(), 0) + WireFrames.text(piece, isFirst = false, isLast = false)) }
        }
        rig.until("closed") { "closed" in events }
    }
}
