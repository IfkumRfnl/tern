package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.message
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.Outbox
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The minors of the third check (T-0104e 4 and 5): what is woken for nothing, read once, asked for again and again, or kept without a limit. */
class ThirdCheckTest {
    private val clock = FakeClock()

    // Commands that were held up by the store

    private class Sender : OutboxTransport {
        val sent = ArrayList<String>()

        override fun send(command: OutboxCommand) {
            sent += command.commandId
        }
    }

    private fun outbox(store: OutboxStore, transport: OutboxTransport = Sender()): Outbox {
        var ids = 0
        return Outbox(OutboxPorts(transport, store, clock::nowMillis, { "$it-${++ids}" }))
    }

    private fun Outbox.message(thread: String = THREAD) = submit(NewCommand(thread, Effect.Message) { c, _ -> c })

    /** How often it wants to be woken within [millis], and is. */
    private fun wakes(outbox: Outbox, millis: Long): Int {
        val end = clock.now + millis
        var count = 0
        while (true) {
            val at = outbox.wakeAt() ?: return count
            if (at > end) return count
            clock.now = maxOf(clock.now, at)
            outbox.tick()
            check(++count < 5_000) { "woken again and again" }
        }
    }

    @Test
    fun `a command that could not be stored before its send wakes nobody when it cannot be sent`() {
        val rows = Rows()
        val outbox = outbox(rows)
        outbox.connected()
        rows.refuses = { "InFlight" in it.state }
        outbox.message()
        outbox.disconnected()
        rows.refuses = { false }
        // Something else is stored: the store is well.
        outbox.message("thread-2")
        assertTrue(wakes(outbox, 3_600_000) <= 2)
    }

    @Test
    fun `nor while the store goes on failing and nothing can be sent`() {
        val rows = Rows()
        val outbox = outbox(rows)
        outbox.connected()
        rows.refuses = { "InFlight" in it.state }
        outbox.message()
        outbox.disconnected()
        assertTrue(wakes(outbox, 3_600_000) <= 2)
    }

    @Test
    fun `nor when it is too old`() {
        val rows = Rows()
        val sender = Sender()
        val outbox = outbox(rows, sender)
        outbox.connected()
        rows.refuses = { "InFlight" in it.state }
        outbox.submit(NewCommand(THREAD, Effect.Receipt) { c, _ -> c })
        wakes(outbox, 200_000)
        rows.refuses = { false }
        assertEquals(OutboxStatus.NotSent, outbox.list(THREAD).single().status)
        wakes(outbox, 120_000)
        assertTrue(wakes(outbox, 3_600_000) <= 1)
        assertTrue(sender.sent.isEmpty())
    }

    @Test
    fun `it goes out when the store is well again`() {
        val rows = Rows()
        val sender = Sender()
        val outbox = outbox(rows, sender)
        outbox.connected()
        rows.refuses = { "InFlight" in it.state }
        val id = outbox.message()
        rows.refuses = { false }
        outbox.message("thread-2")
        wakes(outbox, 5_000)
        assertTrue(id in sender.sent)
    }

    // One more read

    /** Fails the first [failures] reads of each row. */
    private class Forgetful(private val rows: Rows, private val failures: Int) : OutboxStore by rows {
        private val reads = HashMap<String, Int>()

        override fun read(commandId: String): OutboxRow? {
            check(reads.merge(commandId, 1, Int::plus)!! > failures) { "busy" }
            return rows.rows[commandId]
        }
    }

    @Test
    fun `a row that can be read the second time is not unreadable`() {
        val rows = Rows()
        val id = outbox(rows).message()
        assertEquals(OutboxStatus.Queued, outbox(Forgetful(rows, 1)).status(id))
        assertEquals(OutboxStatus.Unreadable, outbox(Forgetful(rows, 2)).status(id))
    }

    // A stream that is caught up and breaks again

    /** Every subscription is served at once, and breaks [afterMillis] after it was caught up. */
    private inner class Breaking(private val afterMillis: Long) : FakeTransport() {
        val at = ArrayList<Long>()

        override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable {
            at += clock.now
            var isCancelled = false
            clock.after(10) { if (!isCancelled) sink.send(snapshot(), SYNCHRONIZED) }
            clock.after(10 + afterMillis) { if (!isCancelled) sink.failed(StreamFailure.Unreadable) }
            return Cancellable { isCancelled = true }
        }
    }

    private fun breaking(afterMillis: Long): Breaking = Breaking(afterMillis).also { transport ->
        ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), clock)) { _, _ -> }.also { it.open() }.connected(true)
    }

    @Test
    fun `a stream that breaks whenever it is caught up is asked for with growing waits`() {
        for (after in listOf(0L, 500L, 5_000L)) {
            val transport = breaking(after)
            clock.advance(60_000)
            assertTrue(transport.at.size <= 12, "${transport.at.size} snapshots in a minute, broken after $after ms")
        }
    }

    @Test
    fun `the same for the inbox`() {
        val at = ArrayList<Long>()
        val transport = object : FakeTransport() {
            override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable {
                at += clock.now
                clock.after(10) { sink.received(listOf(ShellInput.decode("""{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[],"archivedThreads":[],"projects":[]}}"""))) }
                clock.after(20) { sink.failed(StreamFailure.Unreadable) }
                return Cancellable { }
            }
        }
        val session = ShellSession(SyncPorts(transport, FakeHttp(), FakeStore(), clock)) { _, _ -> }
        session.open()
        session.connected(null)
        clock.advance(60_000)
        assertTrue(at.size <= 12, "${at.size} snapshots in a minute")
    }

    @Test
    fun `one that was well for half a minute begins anew`() {
        val transport = breaking(31_000)
        clock.advance(400_000)
        val waits = transport.at.zipWithNext { a, b -> b - a - 31_010 }
        assertTrue(waits.size > 8 && waits.all { it <= 1_000 }, "$waits")
    }

    // Texts and values without a limit

    @Test
    fun `what a stream says when it is refused is cut`() {
        val transport = FakeTransport()
        val session = ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), clock)) { _, _ -> }.also { it.open() }
        session.connected(true)
        transport.threadSinks.last().failed(StreamFailure.Refused("x"))
        transport.threadSinks.last().failed(StreamFailure.Refused("no ".repeat(1_000_000)))
        assertTrue(session.state.error!!.length in 100..2_000, "${session.state.error!!.length}")
    }

    @Test
    fun `values that are held until a thread is caught up have a limit`() {
        val transport = FakeTransport()
        val session = ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), clock, { _, _ -> })) { _, _ -> }.also { it.open() }
        session.connected(true)
        val sink = transport.threadSinks.last()
        sink.send(snapshot())
        val text = "x".repeat(1_000_000)
        repeat(15) { sink.send(event(101L + it, "message.updated", message(1, text))) }
        assertEquals(0, transport.cancelled, "15 MB")
        repeat(3) { sink.send(event(201L + it, "message.updated", message(1, text))) }
        assertTrue(transport.cancelled > 0, "18 MB were held")
        clock.advance(1_000)
        assertEquals(null, transport.threadRequests.last().afterSequence, "from a snapshot")
    }

    @Test
    fun `what was held once is not counted again`() {
        val transport = FakeTransport()
        val session = ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), clock, { _, _ -> })) { _, _ -> }.also { it.open() }
        session.connected(true)
        val text = "x".repeat(1_000_000)
        transport.threadSinks.last().send(snapshot())
        repeat(3) { round ->
            repeat(10) { transport.threadSinks.last().send(event(101L + 10 * round + it, "message.updated", message(1, text))) }
            transport.threadSinks.last().send(SYNCHRONIZED)
            assertEquals(null, session.state.error)
            assertEquals(dev.terncode.sync.thread.ThreadStatus.Live, session.state.status, "round $round")
            session.resubscribe()
        }
        assertEquals(4, transport.threadRequests.size)
    }

    @Test
    fun `what was applied is not held any more`() {
        val transport = FakeTransport()
        val session = ThreadSession(THREAD, SyncPorts(transport, FakeHttp(), FakeStore(), clock, { _, _ -> })) { _, _ -> }.also { it.open() }
        session.connected(true)
        transport.threadSinks.last().send(snapshot(), SYNCHRONIZED)
        val text = "x".repeat(1_000_000)
        repeat(40) { transport.threadSinks.last().send(event(101L + it, "message.updated", message(1, text))) }
        assertEquals(0, transport.cancelled)
        assertFalse(session.state.error != null)
    }
}
