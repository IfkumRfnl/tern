package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadSession
import java.io.File
import java.lang.management.ManagementFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What one streamed value costs from the sink to the listener, through the whole session. Decoding is another thread's. */
class SessionCostTest {
    private fun note(text: String) {
        println("TC_EVIDENCE $text")
        File("build/sync-cost.txt").apply { parentFile.mkdirs() }.appendText(text + "\n")
    }

    private val thread = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private class Rig(private val size: Int, isRunning: Boolean) {
        private val transport = FakeTransport()
        var told = 0
        val session = ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), FakeClock())) { _, change -> if (!change.isEmpty) told++ }
        private var sequence = 1_000L
        private var items = size

        init {
            session.open()
            session.connected(true)
            // A run per ten items, as turns make them.
            val runs = (1..maxOf(1, size / 10)).joinToString(",") { Synthetic.run("old-$it", "completed") } + "," + Synthetic.run(status = if (isRunning) "running" else "completed")
            transport.threadSinks.last().send(Synthetic.snapshot(items = size, runs = runs), SYNCHRONIZED)
        }

        private val text = "x".repeat(200)

        fun streaming(count: Int): List<ThreadInput> = List(count) {
            val value = if (it % 2 == 0) Synthetic.event(++sequence, "turn-item.updated", Synthetic.item(size, text)) else Synthetic.event(++sequence, "message.updated", Synthetic.message(size, text))
            ThreadInput.decode(value)
        }

        fun appending(count: Int): List<ThreadInput> = List(count) { ThreadInput.decode(Synthetic.event(++sequence, "turn-item.updated", Synthetic.item(++items, text))) }

        fun receive(value: ThreadInput) = transport.threadSinks.last().received(listOf(value))
    }

    /** Nanoseconds and bytes per value, the middle of many rounds. */
    private fun cost(size: Int, isRunning: Boolean = true, rounds: Int = 60, values: Rig.() -> List<ThreadInput>): Pair<Double, Double> {
        val rig = Rig(size, isRunning)
        val nanos = DoubleArray(rounds)
        val bytes = DoubleArray(rounds)
        for (round in 0 until rounds) {
            val all = rig.values()
            val told = rig.told
            val allocated = thread.currentThreadAllocatedBytes
            val start = System.nanoTime()
            for (value in all) rig.receive(value)
            nanos[round] = (System.nanoTime() - start).toDouble() / all.size
            bytes[round] = (thread.currentThreadAllocatedBytes - allocated).toDouble() / all.size
            assertEquals(told + all.size, rig.told)
        }
        return nanos.sorted()[rounds / 2] to bytes.sorted()[rounds / 2]
    }

    private fun check(what: String, isRunning: Boolean, rounds: Int, values: Rig.() -> List<ThreadInput>) {
        repeat(2) { cost(100, isRunning, rounds, values); cost(5_000, isRunning, rounds, values) }
        val (small, large, huge) = listOf(100, 5_000, 20_000).map { cost(it, isRunning, rounds, values) }
        note("session, $what: 100 items %.0f ns %.0f B, 5000 items %.0f ns %.0f B, 20000 items %.0f ns %.0f B".format(small.first, small.second, large.first, large.second, huge.first, huge.second))
        // The table of blocks is all that may grow: 4 bytes per 64 items, for rows, items and records.
        assertTrue(large.second < small.second * 2 + 600) { "$what: ${small.second} B at 100 items, ${large.second} B at 5000" }
        // Time depends on the load of the machine, but a walk through a list of 20,000 is ten times as much as this allows.
        assertTrue(huge.first < small.first * 5 + 2_500) { "$what: ${small.first} ns at 100 items, ${huge.first} ns at 20000" }
    }

    @Test
    fun `a streamed update costs the session the same at 100 and at 5000 items`() = check("streamed update", isRunning = true, rounds = 60) { streaming(400) }

    @Test
    fun `an update of a thread at rest costs the session the same at 100 and at 5000 items`() = check("update at rest", isRunning = false, rounds = 60) { streaming(400) }

    @Test
    fun `a new row at the end costs the session the same at 100 and at 5000 items`() = check("appended row", isRunning = true, rounds = 12) { appending(100) }
}
