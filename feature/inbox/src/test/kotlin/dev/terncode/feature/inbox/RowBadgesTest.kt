package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.sync.BackgroundTasks
import dev.terncode.feature.inbox.sync.IssueRows
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.protocol.decode.direct.DirectDecoder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RowBadgesTest {
    private fun thread(more: String) = DirectDecoder.shellPage(
        """{"snapshotSequence":1,"threads":[{"id":"t","projectId":"p","title":"T","providerInstanceId":"codex","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-01T00:00:00.000Z",$more}],"counts":[]}""",
    ).single()

    @Test
    fun `a row shows the linked issue and counts only the subagents at work`() {
        val t = thread(""""issues":[{"tracker":"github","host":"github.com","scope":"a/b","key":"12","projectId":"p","url":"https://github.com/a/b/issues/12","displayKey":"#12","title":"x"}],"pendingBackgroundTasks":[{"kind":"subagent"},{"kind":"command"},{"kind":"subagent"}]""")
        assertEquals("#12", IssueRows.of(t.issues))
        assertEquals(2, BackgroundTasks.subagents(t.pendingBackgroundTasks))
        assertNull(IssueRows.of(thread(""""issues":[]""").issues))
    }

    private fun row(more: String) = checkNotNull(ShellRows.row("env", thread(more), RowProject("env", "p", "reef", "R", 0), NOW))

    /** T3 cdfc3a783: while the run is active the server counts subagents in `runningSubagentCount`; the pending tasks are still empty. */
    @Test
    fun `the subagent badge takes the server's running count before the pending tasks`() {
        assertEquals(3, row(""""runningSubagentCount":3,"pendingBackgroundTasks":[]""").marks.subagents)
        assertEquals(1, row(""""pendingBackgroundTasks":[{"kind":"subagent"}]""").marks.subagents)
    }

    /** T3 presentThreadShell: without `latestRunCompletedAt` (an older server) an idle run finished at `updatedAt`. */
    @Test
    fun `a finished run is unread on a server that does not say when it completed`() {
        val run = """"latestRunId":"r","status":"idle","lastVisitedAt":"2026-05-31T00:00:00.000Z""""
        assertTrue(row(run).place.unread)
        assertFalse(row("""$run,"latestRunCompletedAt":null""").place.unread, "a server that says null means no completion")
    }

    private companion object {
        val NOW = java.time.Instant.parse("2026-06-02T00:00:00.000Z").toEpochMilli()
    }
}
