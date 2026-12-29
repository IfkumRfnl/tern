package dev.terncode.sync

import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.Synthetic.thread
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxPorts
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxTransport
import dev.terncode.sync.outbox.RefusalKind
import dev.terncode.sync.thread.CachedThread
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T-0104e 3: a rejected message always has an exit, with the pages and the rollbacks of a real thread. */
class EnvironmentExitTest {
    private class Rig(val store: FakeStore = FakeStore(), val rows: Rows = Rows()) {
        val clock = FakeClock()
        val transport = FakeTransport()
        val http = FakeHttp()
        val sent = ArrayList<OutboxCommand>()
        private var ids = 0
        val env = EnvironmentSync(
            SyncPorts(transport, http, store, clock, { _, _ -> }),
            OutboxPorts(
                object : OutboxTransport { override fun send(command: OutboxCommand) { sent += command } },
                rows, clock::nowMillis, { "$it-sent-${++ids}" }, serverMillis = { Instant.parse(SENT).toEpochMilli() },
            ),
        ) { _, _ -> }.also { it.start() }

        val sink get() = transport.threadSinks.last()

        /** The inbox's stream says it is synchronized too, so that its watchdog (shell.ts SHELL_SYNC_COMPLETION_TIMEOUT) rests. */
        fun connect() {
            env.connected(ServerTraits(null, pagedThreadSnapshots = true))
            transport.shellSinks.last().received(listOf(dev.terncode.sync.shell.ShellInput.decode("""{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[],"archivedThreads":[],"projects":[]}}"""), dev.terncode.sync.shell.ShellInput.decode("""{"kind":"synchronized"}""")))
        }

        fun submit() = env.submit(NewCommand(THREAD, Effect.Message) { c, m -> "$c $m" })

        fun refuse(id: String, kind: RefusalKind = RefusalKind.BeforeAnything) = env.reply(id, OutboxReply.Refused("no", kind))

        val item get() = env.commands(THREAD).single()

        /** Rejected; the outbox asks for the thread by itself. */
        fun rejected(): String = submit().also {
            refuse(it)
            assertEquals(OutboxStatus.Rejected, env.status(it))
            assertFalse(item.canDiscard)
            clock.advance(1)
        }
    }

    private fun window(at: String, cursor: String = "c-1", sequence: Long = 100) =
        snapshot(sequence, 1, history = ""","hasMoreHistory":true,"historyCursor":"$cursor"""") { item(it, at = at, ordinal = 9_000_001) }

    private fun page(at: String, next: String?) =
        """{"snapshotSequence":100,"items":[{"position":0,"visibility":"local","sourceThreadId":"$THREAD","sourceItemId":"p-$next","item":${item(5, at = at, ordinal = 8_000_001)}}],"nextCursor":${next?.let { "\"$it\"" }},"hasMoreHistory":${next != null}}"""

    private fun kept(text: String) = text.replace("\"kind\":\"snapshot\",", "").let { CachedThread.decode(it).encode() }

    // The rollback that was known before the first send

    @Test
    fun `a thread that was rolled back long ago and was not followed at the first send`() {
        val rig = Rig()
        rig.connect()
        val shown = rig.env.openThread(THREAD) { _, _ -> }
        rig.sink.send(snapshot(thread = thread(rollback = "first")), SYNCHRONIZED)
        shown.close()
        rig.rejected()
        rig.sink.send(SYNCHRONIZED)
        assertTrue(rig.item.canDiscard && !rig.item.mayHaveArrived, "the rollback is the one that was kept")
    }

    @Test
    fun `nor was there a connection when it was shown, or a process`() {
        for (isShown in listOf(true, false)) {
            val store = FakeStore()
            store.threads[THREAD] = kept(snapshot(thread = thread(rollback = "first")))
            val rows = Rows()
            val before = Rig(store, rows)
            before.submit()
            val rig = Rig(store, rows)
            if (isShown) rig.env.openThread(THREAD) { _, _ -> }
            rig.connect()
            rig.refuse(rig.sent.single().commandId)
            assertEquals(OutboxStatus.Rejected, rig.item.status)
            rig.clock.advance(1)
            rig.sink.send(snapshot(thread = thread(rollback = "first")), SYNCHRONIZED)
            assertTrue(rig.item.canDiscard && !rig.item.mayHaveArrived, "shown $isShown")
        }
    }

    @Test
    fun `another rollback than the one that was kept is no proof`() {
        val rig = Rig()
        rig.connect()
        val shown = rig.env.openThread(THREAD) { _, _ -> }
        rig.sink.send(snapshot(thread = thread(rollback = "first")), SYNCHRONIZED)
        shown.close()
        rig.rejected()
        rig.sink.send(event(101, "thread.metadata-updated", thread(rollback = "second")), SYNCHRONIZED)
        assertTrue(rig.item.canDiscard && rig.item.mayHaveArrived, "there is nothing more to look at, and it may have arrived")
    }

    // Nothing more to look at

    @Test
    fun `a history that is there from its beginning and proves nothing`() {
        val rig = Rig()
        rig.connect()
        val id = rig.rejected()
        rig.sink.send(snapshot(thread = thread(rollback = "some")), SYNCHRONIZED)
        assertTrue(rig.item.canDiscard && rig.item.mayHaveArrived)
        assertTrue(rig.env.discard(id))
        assertNull(rig.env.status(id))
    }

    @Test
    fun `five pages that do not reach back`() {
        val rig = Rig()
        rig.connect()
        val id = rig.rejected()
        repeat(4) { rig.http.pages += page(AFTER, "c-${it + 2}") }
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        assertFalse(rig.item.canDiscard, "four pages, and the fifth could not be had")
        rig.http.pages += page(AFTER, "c-9")
        rig.clock.advance(20_000)
        assertEquals(OutboxStatus.Rejected, rig.env.status(id))
        assertTrue(rig.item.canDiscard && rig.item.mayHaveArrived)
        assertTrue(rig.env.discard(id))
        rig.clock.advance(600_000)
        assertTrue(rig.clock.isIdle)
    }

    @Test
    fun `a page that proves it makes the difference`() {
        val rig = Rig()
        rig.connect()
        rig.rejected()
        rig.http.pages += page(AFTER, "c-2")
        rig.http.pages += page(BEFORE, "c-3")
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        assertTrue(rig.item.canDiscard && !rig.item.mayHaveArrived)
    }

    @Test
    fun `an uncertain one is not let go for that`() {
        val rig = Rig()
        rig.connect()
        val id = rig.submit()
        rig.env.disconnected()
        rig.clock.advance(130_000)
        rig.connect()
        repeat(9) { rig.http.pages += page(AFTER, "c-${it + 2}") }
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        rig.clock.advance(1_000)
        assertEquals(OutboxStatus.Unknown, rig.env.status(id))
        assertFalse(rig.item.canDiscard)
        assertFalse(rig.env.discard(id))
    }

    @Test
    fun `one that was not looked for yet is not let go because of another`() {
        val rig = Rig()
        rig.connect()
        rig.rejected()
        rig.sink.send(snapshot(thread = thread(rollback = "some")), SYNCHRONIZED)
        val second = rig.submit()
        rig.refuse(second)
        assertEquals(listOf(true, false), rig.env.commands(THREAD).map { it.canDiscard })
    }

    @Test
    fun `connections that come and go do not ask for more pages, also when the thread is left in between`() {
        val rig = Rig()
        rig.connect()
        rig.rejected()
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        repeat(60) {
            rig.env.disconnected()
            rig.clock.advance(5_000)
            rig.connect()
            rig.clock.advance(1)
            repeat(5) { n -> rig.http.pages += page(AFTER, "c-${n + 2}") }
            rig.sink.send(window(AFTER, sequence = 200L + it), SYNCHRONIZED)
            rig.http.pages.clear()
        }
        assertTrue(rig.http.historyCalls.size in 20..31, "${rig.http.historyCalls.size} pages in five minutes")
        assertTrue(rig.item.canDiscard && rig.item.mayHaveArrived)
    }

    @Test
    fun `another connection looks again`() {
        val rig = Rig()
        rig.connect()
        rig.rejected()
        rig.sink.send(snapshot(thread = thread(rollback = "some")), SYNCHRONIZED)
        assertTrue(rig.item.canDiscard)
        rig.env.disconnected()
        assertFalse(rig.item.canDiscard, "nobody can look now")
        rig.connect()
        assertFalse(rig.item.canDiscard, "nor has anybody yet")
    }

    private companion object {
        const val BEFORE = "2026-06-20T00:00:00.000Z"
        const val SENT = "2026-06-21T00:00:00.000Z"
        const val AFTER = "2026-06-22T00:00:00.000Z"
    }
}
