package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.message
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadResume
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which threads an environment opens and leaves, what they say to the outbox, and its end. */
class EnvironmentThreadsTest {
    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val http = FakeHttp()
    private val store = FakeStore()
    private val rows = Rows()
    private val sent = ArrayList<OutboxCommand>()
    private val told = ArrayList<String>()
    private var breaks = false
    private var ids = 0
    private val traits = ServerTraits(null, pagedThreadSnapshots = true)
    private val env = EnvironmentSync(
        SyncPorts(transport, http, store, clock, { _, _ -> }),
        OutboxPorts(
            object : OutboxTransport {
                override fun send(command: OutboxCommand) {
                    sent += command
                    check(!breaks) { "broken" }
                }
            },
            rows, clock::nowMillis, { "$it-sent-${++ids}" }, { _, id -> told += id },
        ),
    ) { _, _ -> }.also { it.start() }

    private val sink get() = transport.threadSinks.last()

    /** The inbox's stream says it is synchronized, so that its watchdog (shell.ts SHELL_SYNC_COMPLETION_TIMEOUT) rests. */
    private fun connected() {
        env.connected(traits)
        transport.shellSinks.last().received(listOf(dev.terncode.sync.shell.ShellInput.decode("""{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[],"archivedThreads":[],"projects":[]}}"""), dev.terncode.sync.shell.ShellInput.decode("""{"kind":"synchronized"}""")))
    }

    private fun submit(effect: Effect = Effect.Message, isUrgent: Boolean = effect != Effect.Message) = env.submit(NewCommand(THREAD, effect, isUrgent) { c, m -> "$c $m" })

    private fun lost(): String {
        connected()
        return submit().also { env.disconnected() }
    }

    // Look-ups

    @Test
    fun `a thread that was deleted on the server while we knew it is found out over HTTP`() {
        connected()
        env.openThread(THREAD) { _, _ -> }.also { sink.send(snapshot(), SYNCHRONIZED) }.close()
        val id = lost()
        connected()
        assertEquals(100L, transport.threadRequests.last().afterSequence)
        http.thread = ThreadLoad.Missing
        sink.failed(StreamFailure.Refused("Thread was not found"))
        clock.advance(300)
        assertEquals(OutboxStatus.Unknown, env.status(id), "half a minute has not passed since it was sent")
        clock.advance(31_000)
        assertEquals(OutboxStatus.NotDelivered, env.status(id))
        val asked = http.threadCalls.size
        clock.advance(120_000)
        assertEquals(asked, http.threadCalls.size, "it is let go")
    }

    @Test
    fun `a delete event is a look-up, and ends what was acknowledged`() {
        connected()
        val open = env.openThread(THREAD) { _, _ -> }
        sink.send(snapshot(), SYNCHRONIZED)
        val acked = submit()
        env.reply(acked, OutboxReply.Accepted(9_000))
        breaks = true
        val lost = submit()
        assertEquals(OutboxStatus.Unknown, env.status(lost))
        sink.send(event(101, "thread.deleted", Synthetic.thread()))
        assertTrue(env.isConfirmed(acked))
        assertEquals(OutboxStatus.Unknown, env.status(lost), "half a minute has not passed since it was sent")
        clock.advance(31_000)
        assertEquals(OutboxStatus.NotDelivered, env.status(lost))
        assertTrue(env.discard(lost))
        open.close()
        assertTrue(rows.rows.isEmpty())
    }

    @Test
    fun `a thread that may not be followed can be discarded from, and is asked for again now and then`() {
        val id = lost()
        connected()
        assertFalse(env.discard(id))
        repeat(10) {
            sink.failed(StreamFailure.Refused("signed out", authorization = true))
            clock.advance(60_000)
        }
        assertEquals(11, transport.threadRequests.size, "once a minute")
        sink.failed(StreamFailure.Refused("signed out", authorization = true))
        submit()
        clock.advance(1_000)
        assertEquals(11, transport.threadRequests.size, "not for the next message")
        assertEquals(OutboxStatus.Unknown, env.status(id))
        env.disconnected()
        assertFalse(env.discard(id), "offline is not that")
        connected()
        assertEquals(12, transport.threadRequests.size, "the next connection may look")
        sink.failed(StreamFailure.Refused("signed out", authorization = true))
        assertTrue(env.commands(THREAD).first().let { it.canDiscard && it.mayHaveArrived })
        assertTrue(env.discard(id))
    }

    @Test
    fun `a thread that fails again and again is asked for once a minute`() {
        val id = lost()
        connected()
        repeat(40) { sink.failed(StreamFailure.Defect); clock.advance(1_000) }
        assertTrue(env.commands(THREAD).single().canDiscard, "40 s of failures")
        val asked = transport.threadRequests.size
        repeat(600) { sink.failed(StreamFailure.Defect); clock.advance(1_000) }
        assertTrue(transport.threadRequests.size - asked in 8..12, "${transport.threadRequests.size - asked} in ten minutes")
        assertTrue(env.discard(id))
        val last = transport.threadRequests.size
        clock.advance(600_000)
        assertEquals(last, transport.threadRequests.size)
    }

    @Test
    fun `a command that makes its thread goes again when the thread is not there`() {
        connected()
        val id = submit(Effect.Receipt, isUrgent = false)
        env.disconnected()
        http.thread = ThreadLoad.Missing
        connected()
        sink.failed(StreamFailure.Refused("Thread was not found"))
        assertEquals(listOf(id, id), sent.map { it.commandId })
        val message = submit()
        env.reply(id, OutboxReply.Accepted(5))
        assertTrue(env.isConfirmed(id))
        assertEquals(message, sent.last().commandId)
        env.reply(message, OutboxReply.Accepted(6))
        assertEquals(OutboxStatus.Acked, env.status(message), "the thread is there now, so its message will be")
    }

    @Test
    fun `making a thread waits for a day, Stop for two minutes`() {
        val create = submit(Effect.Receipt, isUrgent = false)
        val stop = submit(Effect.Receipt)
        clock.advance(130_000)
        assertEquals(listOf(OutboxStatus.Queued, OutboxStatus.NotSent), listOf(create, stop).map(env::status))
        clock.advance(25 * 3_600_000L)
        assertEquals(OutboxStatus.NotSent, env.status(create))
        env.retry(stop)
        env.retry(create)
        assertEquals(listOf(OutboxStatus.Queued, OutboxStatus.NotSent), listOf(create, stop).map(env::status))
    }

    @Test
    fun `an acknowledged message keeps its thread open for two minutes and no longer`() {
        val id = lost()
        connected()
        sink.send(snapshot(), SYNCHRONIZED)
        env.reply(id, OutboxReply.Accepted(9_000))
        val before = transport.cancelled
        clock.advance(100_000)
        assertEquals(before, transport.cancelled)
        clock.advance(30_000)
        assertEquals(before + 1, transport.cancelled)
        assertEquals(OutboxStatus.Acked, env.status(id))
        clock.advance(25 * 3_600_000L)
        assertNull(env.status(id), "and itself for a day")
        assertTrue(clock.isIdle)
    }

    @Test
    fun `what a store could not take is stored by the clock`() {
        connected()
        env.openThread(THREAD) { _, _ -> }
        sink.send(snapshot(), SYNCHRONIZED)
        val id = submit()
        rows.isFull = true
        sink.send(event(101, "message.updated", message(1).replace("message-1", sent.single().messageId!!)))
        assertNull(env.status(id))
        assertEquals(setOf(id), rows.rows.keys)
        rows.isFull = false
        clock.advance(5_000)
        assertTrue(rows.rows.isEmpty())
        assertTrue(clock.isIdle || rows.rows.isEmpty())
    }

    @Test
    fun `a send that could not be stored is made by the clock`() {
        rows.isFull = false
        val id = submit()
        rows.isFull = true
        connected()
        assertTrue(sent.isEmpty())
        rows.isFull = false
        clock.advance(5_000)
        assertEquals(listOf(id), sent.map { it.commandId })
    }

    @Test
    fun `a retry without a connection is over after two minutes, without one`() {
        val id = lost()
        connected()
        sink.send(snapshot(), SYNCHRONIZED)
        env.disconnected()
        clock.advance(130_000)
        connected()
        sink.send(SYNCHRONIZED)
        clock.advance(30_001)
        assertEquals(OutboxStatus.NotDelivered, env.status(id))
        env.disconnected()
        env.retry(id)
        assertEquals(OutboxStatus.Unknown, env.status(id))
        clock.advance(121_000)
        assertEquals(OutboxStatus.NotDelivered, env.status(id))
        assertTrue(clock.isIdle)
    }

    @Test
    fun `an end that could not be stored is stored later`() {
        connected()
        val id = submit()
        rows.isFull = true
        env.reply(id, OutboxReply.Refused("no"))
        assertEquals(OutboxStatus.Rejected, env.status(id))
        assertFalse("Rejected" in rows.rows.getValue(id).state)
        rows.isFull = false
        clock.advance(3_000)
        assertTrue("Rejected" in rows.rows.getValue(id).state)
        sink.send(snapshot(), SYNCHRONIZED)
        clock.advance(20_000)
        assertTrue(clock.isIdle)
    }

    @Test
    fun `a new command and the mark of the one it overtakes are one write`() {
        val id = lost()
        val before = rows.rows.getValue(id)
        rows.refuses = { it.command.commandId != id }
        assertThrows(IllegalStateException::class.java) { submit() }
        assertEquals(mapOf(id to before), rows.rows)
        rows.refuses = { false }
        submit()
        assertEquals(2, rows.rows.size)
        assertTrue(rows.rows.getValue(id) != before)
    }

    @Test
    fun `a screen that throws does not hide the thread from the outbox`() {
        connected()
        env.openThread(THREAD) { _, _ -> error("the screen fails") }
        sink.send(snapshot(), SYNCHRONIZED)
        val id = submit()
        sink.send(event(101, "message.updated", message(1).replace("message-1", sent.single().messageId!!)))
        assertTrue(env.isConfirmed(id))
    }

    @Test
    fun `what is only remembered is not told`() {
        val request = """{"id":"request-1","kind":"command","status":"pending"}"""
        connected()
        val id = submit(Effect.Request("request-1"))
        env.openThread(THREAD) { _, _ -> }
        told.clear()
        sink.send(snapshot(more = ""","runtimeRequests":[$request]"""), SYNCHRONIZED)
        clock.advance(40_000)
        assertEquals(OutboxStatus.InFlight, env.status(id))
        assertTrue(told.isEmpty(), "seen waiting, and overdue")
    }

    @Test
    fun `nothing runs while nothing is awaited`() {
        connected()
        env.openThread(THREAD) { _, _ -> }
        sink.send(snapshot(), SYNCHRONIZED)
        val id = submit()
        env.reply(id, OutboxReply.Refused("no"))
        clock.advance(1)
        sink.send(SYNCHRONIZED)
        clock.advance(20_000)
        assertTrue(clock.isIdle)
    }

    // Handles

    @Test
    fun `a thread that is opened twice belongs to the second, and the first handle does nothing any more`() {
        connected()
        val first = ArrayList<ThreadState>()
        val second = ArrayList<ThreadState>()
        val old = env.openThread(THREAD) { state, _ -> first += state }
        sink.send(snapshot(), SYNCHRONIZED)
        val count = first.size
        val new = env.openThread(THREAD) { state, _ -> second += state }
        assertEquals(3, second.last().data!!.rows.size)
        sink.send(event(101, "turn-item.updated", item(9)), SYNCHRONIZED)
        assertEquals(4, second.last().data!!.rows.size)
        old.close()
        assertEquals(count, first.size)
        sink.send(event(102, "turn-item.updated", item(10)))
        assertEquals(5, second.last().data!!.rows.size)
        new.close()
        new.close()
        assertEquals(transport.threadRequests.size, transport.cancelled)
    }

    @Test
    fun `a thread the outbox opened is the one the user then sees`() {
        val id = lost()
        connected()
        val before = transport.cancelled
        val shown = ArrayList<ThreadState>()
        val open = env.openThread(THREAD) { state, _ -> shown += state }
        assertEquals(1, transport.threadRequests.size)
        sink.send(snapshot(), SYNCHRONIZED)
        assertEquals(3, shown.last().data!!.rows.size)
        env.reply(id, OutboxReply.Accepted(1))
        clock.advance(1_000)
        assertEquals(before, transport.cancelled, "the user looks at it")
        open.close()
        assertEquals(before + 1, transport.cancelled)
    }

    // Threads that were left

    private fun resume(textLength: Int) = ThreadResume(
        ThreadState((ThreadInput.decode(snapshot(items = 2) { item(it, "x".repeat(textLength)) }) as ThreadInput.Snapshot).data, ThreadStatus.Live), 1, true,
    )

    @Test
    fun `threads that were left are kept by number and by size`() {
        val left = LeftThreads()
        for (n in 1..18) left.put("small-$n", resume(10))
        assertEquals((5..18).map { "small-$it" }.toSet(), left.ids)
        for (n in 1..3) left.put("large-$n", resume(900_000))
        assertEquals(setOf("large-2", "large-3"), left.ids.filter { it.startsWith("large") }.toSet())
        left.put("huge", resume(3_000_000))
        assertNull(left.take("huge"))
        assertEquals(2, left.ids.count { it.startsWith("large") }, "one that is too large does not push the others out")
        for (id in left.ids.toList()) left.take(id)
        left.put("large-4", resume(900_000))
        left.put("large-5", resume(900_000))
        assertEquals(setOf("large-4", "large-5"), left.ids, "what was taken does not count")
    }

    // The end

    @Test
    fun `after close nothing is told, sent, saved or asked`() {
        connected()
        var shown = 0
        env.openThread(THREAD) { _, _ -> shown++ }
        sink.send(snapshot(), SYNCHRONIZED)
        val id = submit()
        val waiting = submit(Effect.Receipt)
        val stream = sink
        env.close()
        assertEquals(1, store.saves.size, "what there was is written")
        val before = listOf(shown, told.size, sent.size, store.saves.size, store.shellSaves, transport.threadRequests.size, transport.shellRequests.size)
        stream.send(event(101, "turn-item.updated", item(9)))
        env.reply(id, OutboxReply.Accepted(3))
        connected()
        env.retry(id)
        assertFalse(env.discard(id))
        env.close()
        clock.advance(25 * 3_600_000L)
        assertEquals(before, listOf(shown, told.size, sent.size, store.saves.size, store.shellSaves, transport.threadRequests.size, transport.shellRequests.size))
        assertTrue(clock.isIdle)
        assertThrows(IllegalStateException::class.java) { submit() }
        assertThrows(IllegalStateException::class.java) { env.openThread(THREAD) { _, _ -> } }
        assertEquals(setOf(id, waiting), rows.rows.keys, "the next start looks it up")
    }

    @Test
    fun `a second connected without a disconnected is a new connection`() {
        connected()
        env.openThread(THREAD) { _, _ -> }
        sink.send(snapshot(), SYNCHRONIZED)
        val id = submit()
        connected()
        assertEquals(OutboxStatus.Unknown, env.status(id))
        sink.send(SYNCHRONIZED)
        assertEquals(2, sent.size)
    }
}
