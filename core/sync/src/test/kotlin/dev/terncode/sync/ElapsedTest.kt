package dev.terncode.sync

import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.outbox.ThreadFacts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0104e 5: within a process time is what passed, not what the time of day says: that can be set, by the network too. */
class ElapsedTest {
    private val clock = FakeClock()
    private val rows = Rows()
    private val sent = ArrayList<String>()
    private val overdue = ArrayList<String>()
    private var ids = 0

    private fun start() = Outbox(
        OutboxPorts(
            object : OutboxTransport {
                override fun send(command: OutboxCommand) {
                    sent += command.commandId
                }

                override fun replyOverdue(commandId: String) {
                    overdue += commandId
                }
            },
            rows, clock::nowMillis, { "$it-${++ids}" }, elapsedMillis = clock::elapsedMillis,
        ),
    )

    private var outbox = start()

    private class Shown(private val pending: Set<String> = emptySet()) : ThreadFacts {
        override val sequence get() = 0L

        override fun hasMessage(messageId: String) = false

        override fun isPending(requestId: String) = requestId in pending

        override fun showsAllSince(serverMillis: Long?) = true
    }

    private val jumps = listOf(-30 * DAY, -HOUR, -10_000L, 10_000L, HOUR, 30 * DAY)

    private fun pass(millis: Long) {
        clock.advance(millis)
        outbox.tick()
    }

    private fun set(by: Long) {
        clock.isSetBy += by
        outbox.tick()
    }

    private fun submit(effect: Effect = Effect.Message) = outbox.submit(NewCommand("t", effect) { c, _ -> c })

    private fun lookUp() {
        outbox.connected()
        outbox.synchronized("t", Shown())
    }

    private fun each(test: (Long) -> Unit) {
        for (jump in jumps) {
            rows.rows.clear()
            sent.clear()
            overdue.clear()
            outbox = start()
            test(jump)
        }
    }

    @Test
    fun `a message that was sent just now goes again whatever the clock says`() = each { jump ->
        outbox.connected()
        val id = submit()
        outbox.disconnected()
        set(jump)
        pass(1_000)
        lookUp()
        assertEquals(listOf(id, id), sent, "$jump")
    }

    @Test
    fun `and not after two minutes`() = each { jump ->
        outbox.connected()
        val id = submit()
        outbox.disconnected()
        set(jump)
        pass(121_000)
        lookUp()
        assertEquals(listOf(id), sent, "$jump")
        assertEquals(OutboxStatus.Unknown, outbox.status(id))
    }

    @Test
    fun `nothing is not delivered before half a minute has passed`() = each { jump ->
        outbox.connected()
        val id = submit()
        outbox.disconnected()
        pass(121_000)
        lookUp()
        set(jump)
        pass(29_000)
        assertEquals(OutboxStatus.Unknown, outbox.status(id), "$jump")
        pass(1_001)
        assertEquals(OutboxStatus.NotDelivered, outbox.status(id), "$jump")
    }

    @Test
    fun `a reply is overdue after half a minute`() = each { jump ->
        outbox.connected()
        val id = submit()
        set(jump)
        pass(29_000)
        assertTrue(overdue.isEmpty(), "$jump")
        pass(1_001)
        assertEquals(listOf(id), overdue, "$jump")
    }

    @Test
    fun `an answer is too old after two minutes, not before, but for a clock that was set back`() = each { jump ->
        val id = submit(Effect.Request("r"))
        set(jump)
        val isBack = jump < 0
        assertEquals(if (isBack) OutboxStatus.NotSent else OutboxStatus.Queued, outbox.status(id), "$jump")
        pass(121_000)
        assertEquals(OutboxStatus.NotSent, outbox.status(id), "$jump")
    }

    @Test
    fun `a day is a day`() = each { jump ->
        val id = submit()
        set(jump)
        assertEquals(OutboxStatus.Queued, outbox.status(id), "$jump")
        pass(DAY + 1)
        assertEquals(OutboxStatus.NotSent, outbox.status(id), "$jump")
    }

    @Test
    fun `the store is tried again after two seconds`() = each { jump ->
        outbox.connected()
        rows.refuses = { "InFlight" in it.state }
        submit()
        rows.refuses = { false }
        set(jump)
        assertTrue(sent.isEmpty(), "$jump")
        pass(2_001)
        assertEquals(1, sent.size, "$jump")
    }

    @Test
    fun `a thread that cannot be looked up is waited for half a minute`() = each { jump ->
        outbox.connected()
        val id = submit()
        outbox.disconnected()
        pass(121_000)
        outbox.connected()
        outbox.lookUpFailed("t")
        set(jump)
        outbox.lookUpFailed("t")
        assertFalse(outbox.list("t").single().canDiscard, "$jump")
        pass(30_001)
        outbox.lookUpFailed("t")
        assertTrue(outbox.list("t").single().canDiscard, "$jump")
        assertEquals(OutboxStatus.Unknown, outbox.status(id))
    }

    @Test
    fun `it wakes when the time has passed`() = each { jump ->
        outbox.connected()
        submit()
        set(jump)
        pass(10_000)
        assertEquals(20_001L, outbox.wakeAt()!! - clock.nowMillis(), "$jump")
    }

    @Test
    fun `after a restart there is only the time of day`() {
        outbox.connected()
        val id = submit()
        clock.isSetBy = 500_000
        outbox = start()
        lookUp()
        assertEquals(listOf(id), sent, "two minutes are over")
        pass(29_000)
        assertEquals(OutboxStatus.Unknown, outbox.status(id))
        pass(1_001)
        assertEquals(OutboxStatus.NotDelivered, outbox.status(id))
    }

    @Test
    fun `the clock of the process goes forward`() {
        val thread = SyncThread({ Thread(it, "sync").apply { isDaemon = true } })
        val first = thread.elapsedMillis()
        Thread.sleep(30)
        assertTrue(thread.elapsedMillis() - first in 20..10_000)
        thread.shutdown()
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L
    }
}
