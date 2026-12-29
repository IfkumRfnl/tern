package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UndoStep
import dev.terncode.feature.inbox.select.BulkPrimary
import dev.terncode.feature.inbox.select.Selection
import dev.terncode.feature.inbox.select.planBulk
import dev.terncode.feature.inbox.settle.Dismissals
import dev.terncode.feature.inbox.settle.ThreadUndo
import dev.terncode.feature.inbox.settle.Triage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T3 #49756: what a mixed selection offers, and one undo for the whole batch. */
class SelectionTest {
    private fun row(id: String, bucket: Bucket, pinned: Boolean = false, queued: Boolean = false, until: Long = 0) = InboxRow(
        ThreadKey("env", id), RowProject("env", "p", "reef", "r", 0), "Thread $id",
        RowPlace(bucket, 1, pinned), RowTime(1, 0, until), RowLine(LineKind.Plain), RowMarks(ProviderMark.Claude, queued = queued),
    )

    @Test
    fun `a mixed selection acts on the threads each action fits and counts them only when it is not all of them`() {
        val working = row("w", Bucket.Working, pinned = true)
        val recent = row("r", Bucket.Recent)
        val settled = row("s", Bucket.Settled)
        val settledQueued = row("q", Bucket.Settled, queued = true)
        val snoozed = row("z", Bucket.Snoozed, until = 5_000)
        val plan = planBulk(listOf(working, recent, settled, settledQueued, snoozed))

        assertEquals(BulkPrimary.Settle, plan.primary)
        assertEquals(listOf(working, recent, snoozed), plan.settle)
        // A settled thread with a message waiting to go stays settled.
        assertEquals(listOf(settled), plan.unsettle)
        assertEquals(listOf(snoozed), plan.wake)
        assertFalse(plan.secondaryWake)
        // A turn at work cannot be archived nor marked unread.
        assertFalse(working in plan.archive)
        assertFalse(working in plan.markUnread)
        assertEquals(listOf(working), plan.unpin)
        assertEquals(5, plan.delete.size)
        assertEquals("Settle (3)", plan.label("Settle", plan.settle))
        assertEquals("Delete", plan.label("Delete", plan.delete))

        val sleeping = planBulk(listOf(snoozed, row("y", Bucket.Snoozed, until = 9_000)))
        assertTrue(sleeping.secondaryWake)
        assertEquals(BulkPrimary.Settle, sleeping.primary)
        assertEquals(BulkPrimary.Unsettle, planBulk(listOf(settled)).primary)
        assertNull(planBulk(listOf(settledQueued)).primary)
    }

    @Test
    fun `select all picks the threads in the list, again picks none, and threads that leave the list leave the selection`() {
        val a = ThreadKey("env", "a")
        val b = ThreadKey("env", "b")
        val s = Selection.enter(a)
        val all = s.toggleAll(listOf(a, b))
        assertTrue(all.allSelected(listOf(a, b)))
        assertEquals(0, all.toggleAll(listOf(a, b)).count)
        assertEquals(setOf(b), all.prune(setOf(b)).keys)
        assertFalse(Selection.Idle.toggle(a).active)
    }

    @Test
    fun `one notice undoes a settled batch, putting back only the threads no later action took over`() {
        val sent = ArrayList<InboxAction>()
        val source = object : InboxSource {
            override val state = MutableStateFlow(InboxState())
            override fun dispatch(action: InboxAction) {
                sent += action
            }
        }
        val undo = ThreadUndo { _, _ -> {} }
        val triage = Triage(source, undo, object : Dismissals {
            override fun then(key: String, run: () -> Unit) = run()
        })
        val a = row("a", Bucket.Recent)
        val b = row("b", Bucket.Recent)
        triage.settleAll(listOf(a, b))
        assertEquals(listOf<InboxAction>(InboxAction.Settle(a.key), InboxAction.Settle(b.key)), sent)
        val notice = undo.notice!!
        assertEquals("Settled 2 threads", notice.words)

        // Archiving one takes its undo away; the notice still stands for the other.
        undo.invalidate(b.key, *ThreadUndo.Kind.entries.toTypedArray())
        assertTrue(undo.notice === notice)
        sent.clear()
        undo.undo(notice)
        assertEquals(listOf<InboxAction>(InboxAction.Restore(a.key, listOf(UndoStep.Unsettle(null, known = false)))), sent)
        assertNull(undo.notice)
    }
}
