// Cases of T3 Code packages/client-runtime/src/state/threadSnoozed.test.ts ("canSnooze", "threadWokeAt") and
// apps/mobile/src/features/threads/threadListV2.test.ts ("thread list Woke marker") at 2fe9f932 (MIT, see NOTICE), with
// the rules of threadSettled.ts they test: hasQueuedTurnStart, INDEFINITE_SNOOZE_UNTIL, and threadList.ts queuedThreadKeys.
package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.INDEFINITE_SNOOZE_UNTIL
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.canSnooze
import dev.terncode.feature.inbox.model.isIndefiniteSnooze
import dev.terncode.feature.inbox.model.snoozeLine
import dev.terncode.feature.inbox.sync.ChildAsks
import dev.terncode.feature.inbox.sync.RowExtras
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.ShellThread
import java.time.Instant
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SnoozeRulesTest {
    private val now = ms("2026-04-10T12:00:00.000Z")
    private val project = RowProject("env", "p", "reef", "R", 0)

    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()

    private fun thread(more: String): ShellThread {
        val t = """{"id":"t","projectId":"p","title":"T","providerInstanceId":"codex","createdAt":"2026-04-01T00:00:00.000Z","updatedAt":"2026-04-01T00:00:00.000Z"${if (more.isEmpty()) "" else ",$more"}}"""
        return DirectDecoder.shellPage("""{"snapshotSequence":1,"threads":[$t],"counts":[]}""").single()
    }

    private fun row(more: String, extras: RowExtras = RowExtras.NONE) = checkNotNull(ShellRows.row("env", thread(more), project, now, extras))

    @Test
    fun `allows deferring user input while refusing approvals and subagent requests`() {
        assertFalse(row(""""pendingRuntimeRequest":{"id":"r","kind":"command","createdAt":"2026-04-10T11:00:00.000Z"}""").canSnooze)
        assertTrue(row(""""pendingRuntimeRequest":{"id":"r","kind":"user_input","createdAt":"2026-04-10T11:00:00.000Z"}""").canSnooze)
        assertFalse(row("", RowExtras(childAsks = ChildAsks.Approval)).canSnooze)
        assertFalse(row(""""pendingGuestMessageCount":1""").canSnooze, "a guest that waits would wake it at once")
    }

    @Test
    fun `a message just sent holds the thread out until its run starts, for two minutes at most`() {
        val sent = """"latestUserMessageAt":"2026-04-10T11:59:00.000Z""""
        assertFalse(row(sent).canSnooze, "no run yet")
        assertFalse(row("""$sent,"status":"queued","latestRunId":"r","latestRunRequestedAt":"2026-04-10T11:00:00.000Z"""").canSnooze, "its run is queued")
        assertTrue(row("""$sent,"status":"completed","latestRunId":"r","latestRunRequestedAt":"2026-04-10T11:59:30.000Z"""").canSnooze, "a run began after it")
        assertTrue(row("""$sent,"status":"failed"""").canSnooze, "it failed before a run began")
        assertTrue(row(""""latestUserMessageAt":"2026-04-10T11:57:59.000Z"""").canSnooze, "older than two minutes")
        assertTrue(row(""""latestUserMessageAt":"2026-04-10T12:02:01.000Z"""").canSnooze, "a clock ahead counts the same way")
    }

    @Test
    fun `keeps a timer wake through a plain visit until acknowledgement reaches its timestamp`() {
        val wokeAt = "2026-04-10T11:59:00.000Z"
        val base = """"snoozedAt":"2026-04-10T11:00:00.000Z","snoozedUntil":"$wokeAt","latestUserMessageAt":"2026-04-10T10:30:00.000Z""""
        fun woke(visited: String?) = row(if (visited == null) base else """$base,"lastVisitedAt":"$visited"""").status
        assertEquals(RowStatusKind.Woke, woke(null)?.kind)
        assertEquals(ms(wokeAt), woke(null)?.since)
        assertEquals("Woke", woke(null)?.label(now), "no timer")
        assertEquals(RowStatusKind.Woke, woke("2026-04-10T11:30:00.000Z")?.kind)
        assertNull(woke(wokeAt))
        assertEquals(RowStatusKind.Woke, woke("invalid")?.kind)
        assertNull(row("""$base,"settledOverride":"settled"""").status, "a settled thread")
        assertNull(row(""""snoozedAt":"2026-04-10T11:00:00.000Z","snoozedUntil":"2026-04-11T09:00:00.000Z"""").status, "still snoozed")
    }

    @Test
    fun `an indefinite snooze never wakes by itself and says so`() {
        assertEquals(ms("9999-12-31T23:59:59.000Z"), INDEFINITE_SNOOZE_UNTIL)
        assertTrue(isIndefiniteSnooze(INDEFINITE_SNOOZE_UNTIL))
        assertFalse(isIndefiniteSnooze(ms("2030-01-01T00:00:00.000Z")))
        val snoozed = row(""""snoozedAt":"2026-04-10T11:00:00.000Z","snoozedUntil":"9999-12-31T23:59:59.000Z"""")
        assertEquals(Bucket.Snoozed, snoozed.bucket)
        assertEquals("Until you wake it", snoozeLine(snoozed.time.snoozedUntil, now, ZoneOffset.UTC))
    }

    @Test
    fun `a settled thread with a message waiting to go stays out of Settled`() {
        val settled = """"settledOverride":"settled","settledAt":"2026-04-10T10:00:00.000Z""""
        assertEquals(Bucket.Settled, row(settled).bucket)
        assertEquals(Bucket.Recent, row(settled, RowExtras(queued = true)).bucket)
    }
}
