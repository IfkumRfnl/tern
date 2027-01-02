// The cases of T3 Code apps/mobile/src/features/threads/threadListV2.test.ts ("resolveThreadListV2Status") at 2fe9f932
// (#48707) (MIT, see NOTICE), with the row's words and timer of thread-list-v2-items.tsx.
package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.LinkPhase
import dev.terncode.feature.inbox.model.PendingFacts
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadFacts
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.workingDuration
import dev.terncode.feature.inbox.row.Ticker
import dev.terncode.feature.inbox.sync.ListStatus
import dev.terncode.feature.inbox.sync.RowLink
import dev.terncode.feature.inbox.sync.RowStatuses
import dev.terncode.feature.inbox.sync.StoredRow
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.ShellThread
import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RowStatusesTest {
    private fun thread(more: String): ShellThread {
        val t = """{"id":"t","projectId":"p","title":"T","providerInstanceId":"codex","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-01T00:00:00.000Z",$more}"""
        return DirectDecoder.shellPage("""{"snapshotSequence":1,"threads":[$t],"counts":[]}""").single()
    }

    private val none = ThreadFacts()
    private fun pending(approval: Boolean = false, question: Boolean = false, guests: Int = 0) =
        ThreadFacts(pending = PendingFacts(approval, question, guests = guests))

    @Test
    fun `preserves a cached failed or completed outcome while disconnected`() {
        for (status in listOf("failed", "completed")) {
            val ended = thread(""""status":"$status","latestRunId":"run-ended","latestRunCompletedAt":"2026-06-02T00:00:00.000Z","lastVisitedAt":"2026-06-01T23:59:00.000Z"""")
            val expected = if (status == "failed") ListStatus.Failed else ListStatus.Ready
            assertEquals(expected, RowStatuses.status(ended, none, RowLink(LinkPhase.Reconnecting)), status)
        }
    }

    @Test
    fun `presents cached running work with its connection phase`() {
        val running = thread(""""status":"running","latestRunId":"run-disconnected","activeRunId":"run-disconnected"""")
        val cases = mapOf(
            LinkPhase.Connecting to ListStatus.Connecting, LinkPhase.Reconnecting to ListStatus.Reconnecting,
            LinkPhase.Offline to ListStatus.Offline, LinkPhase.Connected to ListStatus.Working,
        )
        for ((phase, expected) in cases) {
            val link = RowLink(phase)
            assertEquals(expected, RowStatuses.status(running, none, link), phase.name)
            assertEquals(ListStatus.Approval, RowStatuses.status(running, pending(approval = true), link))
            assertEquals(ListStatus.Input, RowStatuses.status(running, pending(question = true), link))
        }
        assertEquals(RowStatus(RowStatusKind.Offline), RowStatuses.of(running, none, RowLink(LinkPhase.Offline)))
        assertEquals("Reconnecting", RowStatuses.of(running, none, RowLink(LinkPhase.Reconnecting))!!.label(0))
        val awaited = """"status":"completed","latestRunId":"r","pendingBackgroundTasks":[{"taskId":"b","kind":"command","awaited":true}]"""
        assertEquals(ListStatus.Offline, RowStatuses.status(thread(awaited), none, RowLink(LinkPhase.Offline)), "background work it waits for")
    }

    /** T3 captainRowStatus: the time between two turns of a captain counts from what the user asked for. */
    @Test
    fun `a captain between turns works while its threads do`() {
        val captain = thread(""""status":"completed","latestRunId":"r","latestUserMessageAt":"2026-06-02T00:00:00.000Z","latestRunCompletedAt":"2026-06-02T00:05:00.000Z","lastVisitedAt":"2026-06-03T00:00:00.000Z"""")
        fun worker(more: String) = thread(""""status":"running","latestRunId":"w","activeRunId":"w","latestRunStartedAt":"2026-06-02T00:03:00.000Z"$more""")
        val asked = Instant.parse("2026-06-02T00:00:00.000Z").toEpochMilli()
        assertEquals(RowStatus(RowStatusKind.Working, asked), RowStatuses.of(captain, none, captainSince = RowStatuses.captainSince(captain, listOf(worker("")))))
        val waits = worker(""","pendingRuntimeRequest":{"id":"q","kind":"command"}""")
        assertNull(RowStatuses.captainSince(captain, listOf(waits)), "it waits for the user")
        assertNull(RowStatuses.of(captain, none))
    }

    @Test
    fun `a parent whose delegated task works elsewhere is working, unless its own state outranks it`() {
        val idle = thread(""""status":"completed","latestRunId":"r","latestRunCompletedAt":"2026-06-02T00:00:00.000Z"""")
        assertEquals(ListStatus.Working, RowStatuses.status(idle, none, RowLink(remoteWorking = true)))
        assertEquals(ListStatus.Ready, RowStatuses.status(idle, none))
        assertEquals(false, RowStatuses.ownsState(idle))
        val failed = thread(""""status":"failed","latestRunId":"r"""")
        assertEquals(true, RowStatuses.ownsState(failed))
        val waiting = thread(""""status":"running","latestRunId":"r","activeRunId":"r","blockedOnThreadWait":true""")
        assertEquals(false, RowStatuses.delegatedIsWorking(waiting), "a task that waits on another thread")
        assertEquals(true, RowStatuses.delegatedIsWorking(thread(""""status":"running","latestRunId":"r","activeRunId":"r"""")))
        assertEquals(dev.terncode.feature.inbox.model.Bucket.Working, dev.terncode.feature.inbox.model.bucketOf(dev.terncode.feature.inbox.sync.ShellRows.facts(idle, remoteWorking = true), 0))
    }

    @Test
    fun `presents thread waits as Waiting while keeping requests and older servers`() {
        val raw = """"status":"running","activeRunId":"run-wait","latestRunId":"run-wait""""
        assertEquals(ListStatus.Working, RowStatuses.status(thread(raw), none))
        val blocked = thread("""$raw,"blockedOnThreadWait":true""")
        assertEquals(ListStatus.Approval, RowStatuses.status(blocked, pending(approval = true, question = true)))
        assertEquals(ListStatus.Input, RowStatuses.status(blocked, pending(question = true)))
        assertEquals(ListStatus.Waiting, RowStatuses.status(blocked, none))
        assertEquals(ListStatus.Working, RowStatuses.status(thread("""$raw,"blockedOnThreadWait":false"""), none))
    }

    @Test
    fun `settles a failure the user opened to ready in the row, keeping the raw status`() {
        val raw = """"status":"failed","latestRunId":"run-failed","latestRunCompletedAt":"2026-06-01T23:59:00.000Z""""
        val failed = thread("""$raw,"lastVisitedAt":"2026-06-02T00:00:00.000Z"""")
        assertEquals(ListStatus.Failed, RowStatuses.status(failed, none))
        assertEquals(ListStatus.Ready, RowStatuses.rowStatus(failed, none))
        assertNull(RowStatuses.of(failed, none), "its time")
        assertEquals(ListStatus.Failed, RowStatuses.rowStatus(thread(raw), none), "never visited")
        assertEquals(RowStatus(RowStatusKind.Limited), RowStatuses.of(thread("""$raw,"lastErrorClass":"usage_limit""""), none))
    }

    @Test
    fun `shows a waiting guest message as Request, after the agent's own requests`() {
        val running = thread(""""status":"running","latestRunId":"r","activeRunId":"r"""")
        assertEquals(ListStatus.Request, RowStatuses.status(running, pending(guests = 1)))
        assertEquals(ListStatus.Input, RowStatuses.status(running, pending(question = true, guests = 1)))
        assertEquals(ListStatus.Approval, RowStatuses.status(running, pending(approval = true, guests = 1)))
    }

    @Test
    fun `a finished run's background work is waiting only when the agent awaits it`() {
        val done = """"status":"completed","latestRunId":"r","latestRunCompletedAt":"2026-06-02T00:00:00.000Z","lastVisitedAt":"2026-06-01T23:59:00.000Z""""
        assertEquals(ListStatus.Ready, RowStatuses.status(thread("""$done,"pendingBackgroundTasks":[{"taskId":"b","kind":"command"}]"""), none), "a dev server")
        assertEquals(ListStatus.Waiting, RowStatuses.status(thread("""$done,"pendingBackgroundTasks":[{"taskId":"b","kind":"command","awaited":true}]"""), none))
    }

    @Test
    fun `preparing reads Setting up, and work is timed from its start`() {
        val start = "2026-06-01T00:00:00.000Z"
        val at = Instant.parse(start).toEpochMilli()
        val preparing = RowStatuses.of(thread(""""status":"preparing","latestRunId":"r","activeRunId":"r","latestRunStartedAt":"$start""""), none)!!
        assertEquals(RowStatus(RowStatusKind.SettingUp, at), preparing)
        assertEquals("Setting up 12s", preparing.label(at + 12_000))
        val working = RowStatuses.of(thread(""""status":"running","latestRunId":"r","activeRunId":"r","activityRunStartedAt":"$start""""), none)!!
        assertEquals("Working 1h 7m", working.label(at + 67 * 60_000 + 5_000))
        val goal = RowStatuses.of(thread(""""status":"running","latestRunId":"r","activeRunId":"r","goal":{"status":"active","objective":"x"}"""), none)!!
        assertEquals("Goal", goal.label(at), "no start known, no timer")
        assertEquals(listOf("0s", "59s", "1m", "59m", "1h 0m"), listOf(0L, 59_999, 60_000, 3_599_999, 3_600_000).map(::workingDuration))
    }

    @Test
    fun `an unseen finished run says Done, and a status outlives the store`() {
        fun row(unread: Boolean, status: RowStatus?, bucket: Bucket = Bucket.Recent) = InboxRow(
            ThreadKey("env", "t"), RowProject("env", "p", "reef", "R", 0), "T", RowPlace(bucket, 0, false, unread),
            RowTime(1_000), RowLine(LineKind.Plain, "x"), RowMarks(ProviderMark.Codex), status = status,
        )
        assertEquals(RowStatusKind.Done, row(unread = true, status = null).shown?.kind)
        assertNull(row(unread = false, status = null).shown)
        assertNull(row(unread = true, status = null, bucket = Bucket.Snoozed).shown)
        val failed = row(unread = true, status = RowStatus(RowStatusKind.Failed))
        assertEquals(RowStatusKind.Failed, failed.shown?.kind)
        val timed = row(unread = false, status = RowStatus(RowStatusKind.Working, 5_000))
        val back = StoredRow.decode("env", "t", "T", Bucket.Recent.ordinal.toLong(), false, StoredRow.encode(timed), 9_000)!!
        assertEquals(timed.status, back.status)
        assertEquals(6_000, Ticker.nextTimer(5_000, 5_400))
        assertEquals(5_000 + 120_000, Ticker.nextTimer(5_000, 5_000 + 61_000))
    }
}
