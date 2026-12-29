package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.run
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
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** How far a look-up of the outbox reaches, and how often it is made (docs/decisions/011.1 and 011.3). */
class EnvironmentLookUpTest {
    /** Keeps the pages that were asked for until the test answers. */
    private class HeldPages : FakeHttp() {
        val held = ArrayList<(HistoryLoad) -> Unit>()

        override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) {
            historyCalls += request
            held += done
        }
    }

    private class Rig(val http: FakeHttp = FakeHttp()) {
        val clock = FakeClock()
        val transport = FakeTransport()
        val sent = ArrayList<OutboxCommand>()
        val told = ArrayList<String>()
        var serverMillis: Long? = Instant.parse(SENT).toEpochMilli()
        private var ids = 0
        private val traits = ServerTraits(null, pagedThreadSnapshots = true)
        val env = EnvironmentSync(
            SyncPorts(transport, http, FakeStore(), clock, { _, _ -> }),
            OutboxPorts(
                object : OutboxTransport { override fun send(command: OutboxCommand) { sent += command } },
                Rows(), clock::nowMillis, { "$it-sent-${++ids}" }, { _, id -> told += id }, serverMillis = { serverMillis },
            ),
        ) { _, _ -> }.also { it.start() }

        val sink get() = transport.threadSinks.last()

        /** The inbox's stream says it is synchronized too, so that its watchdog (shell.ts SHELL_SYNC_COMPLETION_TIMEOUT) rests. */
        fun connect() {
            env.connected(traits)
            transport.shellSinks.last().received(listOf(dev.terncode.sync.shell.ShellInput.decode("""{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[],"archivedThreads":[],"projects":[]}}"""), dev.terncode.sync.shell.ShellInput.decode("""{"kind":"synchronized"}""")))
        }

        fun submit() = env.submit(NewCommand(THREAD, Effect.Message) { c, m -> "$c $m" })

        fun lost(): String {
            connect()
            return submit().also { env.disconnected() }
        }

        /** Sent, lost, over, and a socket again. */
        fun expired(): String = lost().also {
            clock.advance(130_000)
            connect()
        }

        fun status(id: String) = env.status(id)

        /** Half a minute after the first look-up. */
        fun settled() = clock.advance(30_001)

        val item get() = env.commands(THREAD).single()
    }

    private fun window(vararg at: String, ordinal: Int = 1, runs: String = run(), type: String = "assistant_message", more: String = "", cursor: String = "c-1", sequence: Long = 100) = snapshot(
        sequence, at.size, runs, more, """,$MORE"historyCursor":"$cursor"""",
    ) { n -> item(n, at = at[n - 1], ordinal = ordinal + n - 1, type = type, extra = if (type == "user_message") ""","inputIntent":"steer","attachments":[]""" else "") }

    private fun page(vararg items: String, next: String? = "c-2", visibility: String = "local", source: String = THREAD) =
        """{"snapshotSequence":100,"items":[${items.mapIndexed { i, item -> row(i, item, visibility, source) }.joinToString(",")}],"nextCursor":${next?.let { "\"$it\"" }},"hasMoreHistory":${next != null}}"""

    private fun row(at: Int, item: String, visibility: String, source: String) =
        """{"position":$at,"visibility":"$visibility","sourceThreadId":"$source","sourceItemId":"row-$at-${item.hashCode()}","item":$item}"""

    // What proves that it is not there

    @Test
    fun `a row that is older than the first send proves it, one that is not does not`() {
        for ((at, proves) in listOf(BEFORE to true, SENT to false, AFTER to false, "" to false, "soon" to false)) {
            val rig = Rig()
            val id = rig.expired()
            rig.sink.send(window(at, AFTER), SYNCHRONIZED)
            rig.settled()
            assertEquals(if (proves) OutboxStatus.NotDelivered else OutboxStatus.Unknown, rig.status(id), at)
            assertEquals(proves, rig.item.canDiscard, at)
        }
    }

    @Test
    fun `while the server's clock is not known only a whole history proves it`() {
        val rig = Rig().apply { serverMillis = null }
        val id = rig.expired()
        rig.sink.send(window(BEFORE), SYNCHRONIZED)
        rig.settled()
        assertEquals(OutboxStatus.Unknown, rig.status(id))
        rig.env.disconnected()
        rig.connect()
        rig.sink.send(snapshot(), SYNCHRONIZED)
        rig.settled()
        assertEquals(OutboxStatus.NotDelivered, rig.status(id))
    }

    /** TurnItemPositionStore.ts: a run's number times a million. A window has the runs of its rows, those that are active or wait, and no others. */
    @Test
    fun `a row says by its own position which run it is of`() {
        val later = Instant.parse(AFTER).toString()
        for (ordinal in listOf(1, 1_000_001, 7_000_010, 41_000_003)) for (runs in listOf("", run(), run("run-99", "running", 99).replace(Synthetic.TIME, later))) {
            val rig = Rig()
            val id = rig.expired()
            rig.sink.send(window(BEFORE, ordinal = ordinal, runs = runs), SYNCHRONIZED)
            rig.clock.advance(30_001)
            assertEquals(OutboxStatus.NotDelivered, rig.status(id), "$ordinal, $runs")
        }
    }

    /** Orchestrator.ts failQueuedRunStart: such a run never began, and one that waited before it can begin later and stand before it. */
    @Test
    fun `an error row may stand behind what comes later`() {
        val rig = Rig()
        val id = rig.expired()
        rig.sink.send(window(BEFORE, ordinal = 8_000_001, type = "error"), SYNCHRONIZED)
        rig.clock.advance(30_001)
        assertEquals(OutboxStatus.Unknown, rig.status(id))
    }

    @Test
    fun `an interrupt request that comes with a page is not part of it`() {
        val rig = Rig()
        val id = rig.expired()
        val request = item(7, at = BEFORE, type = "run_interrupt_request", extra = ""","message":"stop"""")
        rig.http.pages += page(request, item(8, at = AFTER, ordinal = 2))
        rig.http.pages += page(item(9, at = BEFORE))
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        assertEquals(2, rig.http.historyCalls.size, "the first page was not enough")
        rig.settled()
        assertEquals(OutboxStatus.NotDelivered, rig.status(id))
    }

    @Test
    fun `rows of other threads and made-up rows prove nothing`() {
        for ((visibility, source) in listOf("inherited" to "thread-0", "synthetic" to THREAD, "local" to "thread-0")) {
            val rig = Rig()
            val id = rig.expired()
            rig.http.pages += page(item(7, at = BEFORE), visibility = visibility, source = source)
            rig.sink.send(window(AFTER), SYNCHRONIZED)
            rig.settled()
            assertEquals(OutboxStatus.Unknown, rig.status(id), visibility)
        }
    }

    @Test
    fun `a run that names the message shows that it arrived`() {
        val rig = Rig()
        val id = rig.expired()
        rig.sink.send(window(AFTER, runs = run() + "," + run("run-2", "cancelled", 2, rig.sent.single().messageId!!)), SYNCHRONIZED)
        assertTrue(rig.env.isConfirmed(id))
    }

    @Test
    fun `an item outside of the window shows it too`() {
        val rig = Rig()
        val id = rig.expired()
        val hidden = item(1, type = "user_message", at = AFTER, message = rig.sent.single().messageId!!, extra = ""","inputIntent":"queued_turn","attachments":[]""")
        rig.sink.send(snapshot(items = 0, more = ""","x":1""", history = ""","historyCursor":"c","hasMoreHistory":true""").replace(""""turnItems":[]""", """"turnItems":[$hidden]"""), SYNCHRONIZED)
        assertTrue(rig.env.isConfirmed(id))
    }

    // A rollback

    @Test
    fun `what was rolled back since the first send is no proof, not even of a whole history`() {
        for ((at, proves) in listOf(BEFORE to true, SENT to false, AFTER to false, null to false)) {
            val rig = Rig()
            val id = rig.expired()
            rig.sink.send(snapshot(runs = run() + "," + run("run-2", "rolled_back", 2, completed = at)), SYNCHRONIZED)
            rig.settled()
            assertEquals(if (proves) OutboxStatus.NotDelivered else OutboxStatus.Unknown, rig.status(id), "$at")
        }
    }

    /** A window has no runs but those of its rows, so the thread's last rollback has to tell. */
    @Test
    fun `nor is one that only the thread tells of`() {
        for (isLater in listOf(false, true)) {
            val rig = Rig()
            rig.connect()
            rig.env.openThread(THREAD) { _, _ -> }
            rig.sink.send(snapshot(thread = thread(rollback = "first")), SYNCHRONIZED)
            val id = rig.submit()
            rig.env.disconnected()
            rig.clock.advance(130_000)
            rig.connect()
            if (isLater) rig.sink.send(event(101, "thread.metadata-updated", thread(rollback = "second")))
            rig.sink.send(SYNCHRONIZED)
            rig.settled()
            assertEquals(if (isLater) OutboxStatus.Unknown else OutboxStatus.NotDelivered, rig.status(id), "$isLater")
            assertEquals(!isLater, rig.env.discard(id))
        }
    }

    @Test
    fun `one that may have been before the send was not seen then, and is no proof either`() {
        val rig = Rig()
        val id = rig.expired()
        rig.sink.send(snapshot(thread = thread(rollback = "some")), SYNCHRONIZED)
        rig.settled()
        assertEquals(OutboxStatus.Unknown, rig.status(id))
    }

    // Pages

    @Test
    fun `pages are not shown, and what is shown can be kept`() {
        val rig = Rig()
        val id = rig.lost()
        val shown = rig.env.openThread(THREAD) { _, _ -> }
        rig.clock.advance(130_000)
        rig.connect()
        rig.http.pages += page(item(8, at = AFTER, ordinal = 2))
        rig.http.pages += page(item(9, at = BEFORE))
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        rig.settled()
        assertEquals(OutboxStatus.NotDelivered, rig.status(id))
        val state = shown.session.state
        assertEquals(1, state.data!!.rows.size)
        assertEquals(listOf("c-1", false, false, null), with(state.history) { listOf(historyCursor, expanded, loading, error) })
    }

    @Test
    fun `a page of before another window proves nothing`() {
        val http = HeldPages()
        val rig = Rig(http)
        val id = rig.expired()
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        rig.sink.send(window(AFTER, cursor = "c-9", sequence = 900))
        http.held.single()(HistoryLoad.Page(DirectDecoder.historyPage(page(item(9, at = BEFORE), next = null))))
        rig.settled()
        assertEquals(OutboxStatus.Unknown, rig.status(id))
        assertEquals(listOf("c-1", "c-9"), http.historyCalls.map { it.cursor }, "the other window is followed from its own beginning")
    }

    @Test
    fun `a window that was replaced proves nothing any more`() {
        val rig = Rig()
        rig.connect()
        rig.env.openThread(THREAD) { _, _ -> }
        rig.sink.send(window(BEFORE), SYNCHRONIZED)
        val id = rig.submit()
        // The outbox looks at the old window.
        rig.sink.send(event(101, "message.updated", Synthetic.message(1)))
        rig.env.disconnected()
        rig.clock.advance(130_000)
        rig.connect()
        rig.sink.send(window(AFTER, cursor = "c-9", sequence = 900), SYNCHRONIZED)
        rig.settled()
        assertEquals(OutboxStatus.Unknown, rig.status(id))
    }

    @Test
    fun `a page that comes after the socket is gone is not waited for`() {
        val http = HeldPages()
        val rig = Rig(http)
        val id = rig.expired()
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        rig.env.disconnected()
        rig.connect()
        rig.sink.send(SYNCHRONIZED)
        assertEquals(2, http.historyCalls.size)
        http.held.first()(HistoryLoad.Failed("late"))
        http.held.last()(HistoryLoad.Page(DirectDecoder.historyPage(page(item(9, at = BEFORE)))))
        rig.settled()
        assertEquals(OutboxStatus.NotDelivered, rig.status(id))
    }

    @Test
    fun `the beginning of the history is the end of the pages`() {
        val rig = Rig()
        val id = rig.expired()
        rig.http.pages += page(item(8, at = AFTER, ordinal = 2), next = null)
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        rig.settled()
        assertEquals(OutboxStatus.NotDelivered, rig.status(id))
        assertEquals(1, rig.http.historyCalls.size)
    }

    @Test
    fun `pages that cannot be had are asked for seldom, and count as failures`() {
        for (pages in listOf(emptyList(), listOf(page(next = "c-1"), page(next = "c-1"), page(next = "c-1")))) {
            val rig = Rig()
            val id = rig.expired()
            rig.http.pages += pages
            rig.sink.send(window(AFTER), SYNCHRONIZED)
            rig.clock.advance(45_000)
            assertFalse(rig.item.canDiscard)
            assertEquals(2, rig.http.historyCalls.size)
            rig.clock.advance(40_000)
            assertTrue(rig.item.canDiscard && rig.item.mayHaveArrived, "80 s without a page")
            assertEquals(OutboxStatus.Unknown, rig.status(id))
            val asked = rig.http.historyCalls.size
            rig.clock.advance(600_000)
            assertEquals(10, rig.http.historyCalls.size - asked, "once a minute")
            rig.http.pages += page(item(9, at = BEFORE))
            rig.clock.advance(60_000)
            assertEquals(OutboxStatus.NotDelivered, rig.status(id), "what a page shows in the end is believed")
        }
    }

    @Test
    fun `after five pages one a minute, until it is found`() {
        val rig = Rig()
        val id = rig.expired()
        repeat(30) { rig.http.pages += page(item(8, at = AFTER, ordinal = 2), next = "c-${it + 2}") }
        rig.sink.send(window(AFTER), SYNCHRONIZED)
        assertEquals(5, rig.http.historyCalls.size)
        rig.clock.advance(600_000)
        assertEquals(15, rig.http.historyCalls.size)
        assertFalse(rig.item.canDiscard, "they come, and prove nothing")
        rig.http.pages.clear()
        rig.http.pages += page(item(9, at = AFTER, type = "user_message", message = rig.sent.single().messageId!!, extra = ""","inputIntent":"turn_start","attachments":[]"""), next = "c-99")
        rig.clock.advance(60_000)
        assertTrue(rig.env.isConfirmed(id))
        assertTrue(rig.clock.isIdle)
    }

    // Failures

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
        rig.settled()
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
        val id = rig.submit()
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
        val id = rig.submit()
        rig.env.reply(id, OutboxReply.Refused("no"))
        assertFalse(rig.item.canDiscard)
        rig.clock.advance(1)
        rig.told.clear()
        rig.sink.send(SYNCHRONIZED)
        assertEquals(listOf(id), rig.told)
        assertTrue(rig.item.canDiscard && !rig.item.mayHaveArrived)
    }

    private companion object {
        const val MORE = """"hasMoreHistory":true,"""
        const val BEFORE = "2026-06-20T00:00:00.000Z"
        const val SENT = "2026-06-21T00:00:00.000Z"
        const val AFTER = "2026-06-22T00:00:00.000Z"
    }
}
