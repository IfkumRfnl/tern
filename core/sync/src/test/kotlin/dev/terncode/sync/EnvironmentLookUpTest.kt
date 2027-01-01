package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.run
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.outbox.RefusalKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** How a thread is looked up for an answer or a Stop that is in doubt, and how often (docs/decisions/011.3). */
class EnvironmentLookUpTest {
    private class Rig {
        val clock = FakeClock()
        val transport = FakeTransport()
        val sent = ArrayList<OutboxCommand>()
        val told = ArrayList<String>()
        private var ids = 0
        private val traits = ServerTraits(null, pagedThreadSnapshots = true)
        val env = EnvironmentSync(
            SyncPorts(transport, FakeHttp(), FakeStore(), clock, { _, _ -> }),
            OutboxPorts(
                object : OutboxTransport { override fun send(command: OutboxCommand) { sent += command } },
                Rows(), clock::nowMillis, { "$it-sent-${++ids}" }, { _, id -> told += id },
            ),
        ) { _, _ -> }.also { it.start() }

        val sink get() = transport.threadSinks.last()

        /** The inbox's stream says it is synchronized too, so that its watchdog (shell.ts SHELL_SYNC_COMPLETION_TIMEOUT) rests. */
        fun connect() {
            env.connected(traits)
            transport.shellSinks.last().received(listOf(dev.terncode.sync.shell.ShellInput.decode("""{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[],"archivedThreads":[],"projects":[]}}"""), dev.terncode.sync.shell.ShellInput.decode("""{"kind":"synchronized"}""")))
        }

        fun submit(effect: Effect) = env.submit(NewCommand(THREAD, effect) { c, m -> "$c $m" })

        fun lost(effect: Effect = Effect.Receipt): String {
            connect()
            return submit(effect).also { env.disconnected() }
        }

        fun status(id: String) = env.status(id)

        val item get() = env.commands(THREAD).single()
    }

    @Test
    fun `a run that names the message shows that it arrived`() {
        val rig = Rig()
        val id = rig.lost(Effect.Message)
        rig.connect()
        assertEquals(listOf(id, id), rig.sent.map { it.commandId }, "nobody has to look first")
        rig.env.openThread(THREAD) { _, _ -> }
        rig.sink.send(snapshot(runs = run() + "," + run("run-2", "cancelled", 2, rig.sent.first().messageId!!)), SYNCHRONIZED)
        assertTrue(rig.env.isConfirmed(id))
    }

    @Test
    fun `a thread that is shown and may not be followed is not asked for again`() {
        val rig = Rig()
        rig.connect()
        rig.env.openThread(THREAD) { _, _ -> }
        rig.sink.failed(StreamFailure.Refused("signed out", authorization = true))
        rig.clock.advance(600_000)
        assertEquals(1, rig.transport.threadRequests.size)
    }

    @Test
    fun `a stream that never answers counts as one that failed, and is begun again once a minute`() {
        val rig = Rig()
        val id = rig.lost()
        rig.connect()
        rig.clock.advance(29_000)
        assertFalse(rig.env.discard(id))
        assertEquals(1, rig.transport.threadRequests.size)
        rig.clock.advance(2_000)
        assertTrue(rig.item.canDiscard, "half a minute without a word")
        rig.clock.advance(600_000)
        assertTrue(rig.transport.threadRequests.size in 8..12, "${rig.transport.threadRequests.size}")
        rig.sink.send(snapshot(), SYNCHRONIZED)
        rig.clock.advance(30_001)
        assertEquals(OutboxStatus.NotDelivered, rig.status(id), "what it shows in the end is believed")
    }

    @Test
    fun `a stream that never answers is not begun again while the user looks at it, nor one that says something`() {
        val rig = Rig()
        rig.lost()
        rig.connect()
        rig.env.openThread(THREAD) { _, _ -> }
        rig.clock.advance(600_000)
        assertEquals(1, rig.transport.threadRequests.size)
        rig.env.disconnected()
        rig.connect()
        rig.sink.send(snapshot())
        rig.clock.advance(600_000)
        assertEquals(2, rig.transport.threadRequests.size, "it is slow, not silent")
        assertFalse(rig.item.canDiscard)
    }

    @Test
    fun `an uncertain refusal asks for the thread once more on the same socket`() {
        val rig = Rig()
        rig.connect()
        rig.env.openThread(THREAD) { _, _ -> }
        rig.sink.send(snapshot(), SYNCHRONIZED)
        val id = rig.submit(Effect.Receipt)
        rig.env.reply(id, OutboxReply.Refused("busy", RefusalKind.Ambiguous))
        assertEquals(OutboxStatus.Unknown, rig.status(id))
        rig.clock.advance(1)
        assertEquals(listOf(null, 100L), rig.transport.threadRequests.map { it.afterSequence })
        rig.clock.advance(1_000)
        assertEquals(2, rig.transport.threadRequests.size, "not again and again")
        rig.sink.send(SYNCHRONIZED)
        assertEquals(listOf(id, id), rig.sent.map { it.commandId }, "looked up, not there: the identical command")
    }

    @Test
    fun `that a command can be taken back now is told`() {
        val rig = Rig()
        rig.connect()
        rig.env.openThread(THREAD) { _, _ -> }
        rig.sink.send(snapshot(), SYNCHRONIZED)
        val id = rig.submit(Effect.Receipt)
        rig.env.reply(id, OutboxReply.Refused("no"))
        assertFalse(rig.item.canDiscard)
        rig.clock.advance(1)
        rig.told.clear()
        rig.sink.send(SYNCHRONIZED)
        assertEquals(listOf(id), rig.told)
        assertTrue(rig.item.canDiscard && !rig.item.mayHaveArrived)
    }
}
