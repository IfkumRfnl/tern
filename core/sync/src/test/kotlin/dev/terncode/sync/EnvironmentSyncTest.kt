package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.message
import dev.terncode.sync.Synthetic.run
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.thread.ThreadListener
import dev.terncode.sync.thread.ThreadState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The outbox with real threads behind it: what their streams show decides what happens to a command. */
class EnvironmentSyncTest {
    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val sent = ArrayList<OutboxCommand>()
    private val overdue = ArrayList<String>()
    private val rows = LinkedHashMap<String, OutboxRow>()
    private var ids = 0
    private val traits = ServerTraits(null, pagedThreadSnapshots = true)

    private val outboxPorts = OutboxPorts(
        object : OutboxTransport {
            override fun send(command: OutboxCommand) {
                sent += command
            }

            override fun replyOverdue(commandId: String) {
                overdue += commandId
            }
        },
        object : OutboxStore {
            override fun writeAll(rows: List<OutboxRow>) {
                for (row in rows) this@EnvironmentSyncTest.rows[row.command.commandId] = row
            }

            override fun delete(commandId: String) {
                rows.remove(commandId)
            }

            override fun readAll() = rows.values.toList()
        },
        clock::nowMillis,
        { "$it-sent-${++ids}" },
    )

    private fun environment() = EnvironmentSync(SyncPorts(transport, FakeHttp(), FakeStore(), clock), outboxPorts) { _, _ -> }.also { it.start() }

    private val env = environment()
    private val sink get() = transport.threadSinks.last()
    private val shown = ArrayList<ThreadState>()
    private val show = ThreadListener { state, _ -> shown += state }

    private fun send(text: String = "hello", thread: String = THREAD): String =
        env.submit(NewCommand(thread, Effect.Message) { command, message -> "$command $message $text" })

    private fun theMessage() = message(1).replace("message-1", sent.last().messageId!!)

    @Test
    fun `a message is confirmed by the stream of the open thread`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        sink.send(snapshot(), SYNCHRONIZED)
        val id = send()
        assertEquals(1, sent.size)
        env.reply(id, OutboxReply.Accepted(500))
        assertEquals(OutboxStatus.Acked, env.status(id))
        sink.send(event(101, "message.updated", theMessage()))
        assertTrue(env.isConfirmed(id))
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `a receipt that the thread has reached confirms a message outside the window`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        sink.send(snapshot(), SYNCHRONIZED)
        val id = send()
        env.reply(id, OutboxReply.Accepted(120))
        sink.send(event(119, "run.updated", run()))
        assertEquals(OutboxStatus.Acked, env.status(id))
        sink.send(event(120, "run.updated", run()))
        assertTrue(env.isConfirmed(id))
    }

    @Test
    fun `an uncertain message opens its thread by itself and closes it again`() {
        env.connected(traits)
        val id = send()
        env.disconnected()
        assertEquals(OutboxStatus.Unknown, env.status(id))
        assertTrue(transport.threadRequests.isEmpty())
        env.connected(traits)
        assertEquals(listOf(THREAD), transport.threadRequests.map { it.threadId })
        assertEquals(1, sent.size)
        sink.send(snapshot())
        assertEquals(1, sent.size, "not before the thread is synchronized")
        sink.send(SYNCHRONIZED)
        assertEquals(2, sent.size)
        assertEquals(sent[0], sent[1])
        env.reply(id, OutboxReply.Accepted(101))
        val open = transport.cancelled
        sink.send(event(101, "message.updated", theMessage()))
        assertTrue(env.isConfirmed(id))
        clock.advance(0)
        assertEquals(open + 1, transport.cancelled, "the thread nobody shows is left")
    }

    @Test
    fun `a message held back with the stream is not looked up before it is complete`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        sink.send(snapshot(), SYNCHRONIZED)
        val id = send()
        env.disconnected()
        env.connected(traits)
        sink.send(event(101, "message.updated", theMessage()))
        assertEquals(1, sent.size)
        sink.send(SYNCHRONIZED)
        assertEquals(1, sent.size)
        assertTrue(env.isConfirmed(id))
    }

    @Test
    fun `an answer is confirmed when its request waits no longer`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        val pending = """{"id":"request-1","kind":"command","status":"pending"}"""
        sink.send(snapshot(more = ""","runtimeRequests":[$pending]"""), SYNCHRONIZED)
        val id = env.submit(NewCommand(THREAD, Effect.Request("request-1")) { _, _ -> "accept" })
        sink.send(event(101, "turn-item.updated", item(2)))
        assertEquals(OutboxStatus.InFlight, env.status(id))
        sink.send(event(102, "runtime-request.updated", pending.replace("pending", "resolved")))
        assertEquals(OutboxStatus.InFlight, env.status(id), "by whom is not known yet")
        env.reply(id, OutboxReply.Accepted(102))
        assertTrue(env.isConfirmed(id))
    }

    @Test
    fun `an answer to a request the thread has not heard of yet is not taken for done`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        sink.send(snapshot(), SYNCHRONIZED)
        val id = env.submit(NewCommand(THREAD, Effect.Request("request-9")) { _, _ -> "accept" })
        sink.send(event(101, "turn-item.updated", item(2)))
        assertEquals(OutboxStatus.Queued, env.status(id))
        assertTrue(sent.isEmpty(), "it waits for its request")
        sink.send(event(102, "runtime-request.updated", pending9))
        assertEquals(OutboxStatus.InFlight, env.status(id))
        sink.send(event(103, "runtime-request.updated", pending9.replace("pending", "resolved")))
        env.reply(id, OutboxReply.Accepted(103))
        assertTrue(env.isConfirmed(id))
    }

    private val pending9 = """{"id":"request-9","kind":"command","status":"pending"}"""

    @Test
    fun `an answer to a request that its thread does not hear of is not sent, and holds a Stop up for ten seconds only`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        sink.send(snapshot(), SYNCHRONIZED)
        val id = env.submit(NewCommand(THREAD, Effect.Request("request-9")) { _, _ -> "accept" })
        val stop = env.submit(NewCommand(THREAD, Effect.Receipt) { _, _ -> "stop" })
        clock.advance(9_000)
        assertTrue(sent.isEmpty())
        clock.advance(2_000)
        assertEquals(OutboxStatus.AnsweredElsewhere, env.status(id))
        assertEquals(listOf(stop), sent.map { it.commandId })
    }

    @Test
    fun `a receipt ends it, even if the thread does not show the effect after a reconnect`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        sink.send(snapshot(), SYNCHRONIZED)
        val id = send()
        env.reply(id, OutboxReply.Accepted(9_000))
        env.disconnected()
        env.connected(traits)
        sink.send(SYNCHRONIZED)
        assertEquals(1, sent.size)
        assertEquals(OutboxStatus.Acked, env.status(id))
    }

    @Test
    fun `a message in flight when the process died goes again by itself, after a look`() {
        env.connected(traits)
        val id = send()
        val again = environment()
        assertEquals(OutboxStatus.Unknown, again.status(id))
        again.connected(traits)
        assertEquals(1, sent.size)
        sink.send(snapshot(), SYNCHRONIZED)
        assertEquals(2, sent.size)
        assertEquals(sent[0], sent[1])
    }

    @Test
    fun `a reply that does not come is reported once, the command stays`() {
        env.connected(traits)
        val id = send()
        repeat(40) { clock.advance(1_000) }
        assertEquals(listOf(id), overdue)
        assertEquals(OutboxStatus.InFlight, env.status(id))
    }

    @Test
    fun `two minutes without a connection leave it unknown, the look-up says not delivered`() {
        env.connected(traits)
        val id = send()
        env.disconnected()
        repeat(125) { clock.advance(1_000) }
        assertEquals(OutboxStatus.Unknown, env.status(id))
        assertTrue(clock.isIdle, "and until there is a connection nothing has to be done")
        env.connected(traits)
        sink.send(snapshot(), SYNCHRONIZED)
        clock.advance(30_001)
        assertEquals(OutboxStatus.NotDelivered, env.status(id))
        assertEquals(1, sent.size)
    }

    @Test
    fun `a damaged row is shown, neither sent nor dropped`() {
        rows["command-x"] = OutboxRow(OutboxCommand("command-x", THREAD, "message-x", "body"), "nonsense")
        val again = environment()
        again.connected(traits)
        assertEquals(OutboxStatus.Unreadable, again.status("command-x"))
        assertTrue(sent.isEmpty() && transport.threadRequests.isEmpty())
        assertEquals("body", again.commands(THREAD).single().command.payload)
        assertTrue(again.discard("command-x"))
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `a message on its way cannot be taken back, a refused one can`() {
        env.connected(traits)
        val id = send()
        assertFalse(env.discard(id))
        env.reply(id, OutboxReply.Refused("no"))
        assertEquals("no", env.refusal(id))
        assertEquals(OutboxStatus.Rejected, environment().status(id), "a refusal survives a restart")
        assertFalse(env.discard(id), "nobody has looked since")
        sink.send(snapshot(), SYNCHRONIZED)
        assertTrue(env.discard(id))
        assertTrue(env.commands().isEmpty())
    }

    @Test
    fun `a receipt nobody confirmed is dropped after a day`() {
        env.connected(traits)
        val id = send()
        env.reply(id, OutboxReply.Accepted(9_000))
        clock.now += 23 * 3_600_000L
        assertEquals(OutboxStatus.Acked, environment().status(id))
        clock.now += 2 * 3_600_000L
        assertNull(environment().status(id))
        assertTrue(rows.isEmpty())
    }

    @Test
    fun `a thread that was left comes back as it was`() {
        env.connected(traits)
        val open = env.openThread(THREAD, show)
        sink.send(snapshot(items = 9), SYNCHRONIZED)
        open.close()
        assertEquals(1, transport.cancelled)
        shown.clear()
        env.openThread(THREAD, show)
        assertEquals(9, shown.last().data!!.rows.size)
        assertEquals(100L, transport.threadRequests.last().afterSequence)
    }

    @Test
    fun `threads of one environment do not mix`() {
        env.connected(traits)
        env.openThread(THREAD, show)
        sink.send(snapshot(), SYNCHRONIZED)
        val other = ArrayList<ThreadState>()
        env.openThread("thread-2") { state, _ -> other += state }
        sink.send(event(400, "turn-item.updated", item(5)), SYNCHRONIZED)
        assertNull(other.last().data)
        assertEquals(3, shown.last().data!!.rows.size)
        assertTrue(env.commands(THREAD).isEmpty())
    }
}
