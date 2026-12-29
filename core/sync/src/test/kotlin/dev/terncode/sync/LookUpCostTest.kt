package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.thread.ThreadInput
import java.io.File
import java.lang.management.ManagementFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a streamed value costs in a thread that holds a message of which nobody knows whether it arrived: every value is asked about it. */
class LookUpCostTest {
    private val thread = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private class Rig(private val size: Int) {
        private val transport = FakeTransport()
        private val clock = FakeClock()
        private var sequence = 1_000L
        private val env = EnvironmentSync(
            SyncPorts(transport, FakeHttp(), FakeStore(), clock, { _, _ -> }),
            OutboxPorts(object : OutboxTransport { override fun send(command: OutboxCommand) = Unit }, Rows(), clock::nowMillis, { it + "-sent" }, serverMillis = { 1L }),
        ) { _, _ -> }.also { it.start() }
        private val id: String

        init {
            val traits = ServerTraits(null, pagedThreadSnapshots = true)
            env.connected(traits)
            id = env.submit(NewCommand(THREAD, Effect.Message) { c, _ -> c })
            env.disconnected()
            clock.advance(130_000)
            env.connected(traits)
            val runs = (1..maxOf(1, size / 10)).joinToString(",") { Synthetic.run("old-$it", "completed") } + "," + Synthetic.run()
            transport.threadSinks.last().send(Synthetic.snapshot(items = size, runs = runs, history = ""","historyCursor":"c","hasMoreHistory":true"""), SYNCHRONIZED)
            assertEquals(OutboxStatus.Unknown, env.status(id))
        }

        private val text = "x".repeat(200)

        fun streaming(count: Int): List<ThreadInput> = List(count) {
            val value = if (it % 2 == 0) Synthetic.event(++sequence, "turn-item.updated", Synthetic.item(size, text)) else Synthetic.event(++sequence, "message.updated", Synthetic.message(size, text))
            ThreadInput.decode(value)
        }

        fun receive(value: ThreadInput) = transport.threadSinks.last().received(listOf(value))
    }

    private fun cost(size: Int, rounds: Int = 60): Pair<Double, Double> {
        val rig = Rig(size)
        val nanos = DoubleArray(rounds)
        val bytes = DoubleArray(rounds)
        for (round in 0 until rounds) {
            val all = rig.streaming(400)
            val allocated = thread.currentThreadAllocatedBytes
            val start = System.nanoTime()
            for (value in all) rig.receive(value)
            nanos[round] = (System.nanoTime() - start).toDouble() / all.size
            bytes[round] = (thread.currentThreadAllocatedBytes - allocated).toDouble() / all.size
        }
        return nanos.sorted()[rounds / 2] to bytes.sorted()[rounds / 2]
    }

    @Test
    fun `an uncertain message costs a streamed update the same at 100 and at 5000 items`() {
        repeat(2) { cost(100); cost(5_000) }
        val (small, large, huge) = listOf(100, 5_000, 20_000).map { cost(it) }
        val text = "session, streamed update with an uncertain message: 100 items %.0f ns %.0f B, 5000 items %.0f ns %.0f B, 20000 items %.0f ns %.0f B"
            .format(small.first, small.second, large.first, large.second, huge.first, huge.second)
        println("TC_EVIDENCE $text")
        File("build/sync-cost.txt").apply { parentFile.mkdirs() }.appendText(text + "\n")
        assertTrue(large.second < small.second * 2 + 600) { "${small.second} B at 100 items, ${large.second} B at 5000" }
        assertTrue(huge.first < small.first * 5 + 2_500) { "${small.first} ns at 100 items, ${huge.first} ns at 20000" }
    }
}
