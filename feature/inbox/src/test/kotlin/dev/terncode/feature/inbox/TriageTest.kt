package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.PlaceMemo
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UndoStep
import dev.terncode.feature.inbox.settle.Dismissals
import dev.terncode.feature.inbox.settle.ThreadUndo
import dev.terncode.feature.inbox.settle.Triage
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Settling as T3 does it: the row leaves first, then the command; Undo puts the thread back as it stood. */
class TriageTest {
    private val sent = ArrayList<InboxAction>()
    private val source = object : InboxSource {
        override val state = MutableStateFlow(InboxState())
        override fun dispatch(action: InboxAction) {
            sent += action
        }
    }
    private val timers = ArrayList<() -> Unit>()
    private val undo = ThreadUndo { _, run -> timers += run; { timers.remove(run) } }

    /** The rows on screen: each leaves when the test says so. */
    private val leaving = ArrayList<() -> Unit>()
    private val rows = object : Dismissals {
        override fun then(key: String, run: () -> Unit) {
            leaving += run
        }
    }
    private val triage = Triage(source, undo, rows)
    private val a = ThreadKey("env", "a")
    private val b = ThreadKey("env", "b")

    private fun rowsLeave() {
        val all = leaving.toList()
        leaving.clear()
        all.forEach { it() }
    }

    @Test
    fun `Undo of a settle puts back the earlier anchor, the place in Active, the pin with its order and the snooze, after the row has left`() {
        val until = "2999-01-01T09:00:00Z"
        triage.settle(a, PlaceMemo(pinnedAt = "2026-12-01T10:00:00Z", pinOrderKey = "a0", activeOrderKey = "x", unsettledAt = "2026-12-05T08:00:00Z", snoozedUntil = until))
        // Nothing goes before the row is off the screen.
        assertTrue(sent.isEmpty())
        rowsLeave()
        assertEquals(listOf<InboxAction>(InboxAction.Settle(a)), sent)
        val notice = undo.notice!!
        assertEquals("Settled thread", notice.words)

        undo.undo(notice)
        // T3 #50606: the place in Active comes back too, before the pin (the machine refuses to reorder a pinned thread).
        val steps = listOf(UndoStep.Unsettle("2026-12-05T08:00:00Z", known = true), UndoStep.ReorderActive("x"), UndoStep.Pin("a0", known = true), UndoStep.Snooze(until))
        assertEquals(InboxAction.Restore(a, steps), sent.last())
        assertNull(undo.notice)
        // A second tap does nothing.
        undo.undo(notice)
        assertEquals(2, sent.size)
    }

    @Test
    fun `Undo of a snooze that moved an earlier one puts the earlier one back`() {
        triage.snooze(a, 4_000_000_000_000L, was = 3_000_000_000_000L)
        rowsLeave()
        undo.undo(undo.notice!!)
        assertEquals(InboxAction.Restore(a, listOf(UndoStep.Snooze("2065-01-24T05:20:00Z"))), sent.last())
    }

    @Test
    fun `a newer action takes the place of the notice, and the older Undo does nothing any more`() {
        triage.settle(a, PlaceMemo(activeOrderKey = "k"))
        rowsLeave()
        val settled = undo.notice!!
        triage.snooze(b, 4_000_000_000_000L)
        rowsLeave()
        assertEquals("Snoozed thread", undo.notice!!.words)

        undo.undo(settled)
        assertEquals(listOf(InboxAction.Settle(a), InboxAction.Snooze(b, 4_000_000_000_000L)), sent)

        // Pinning the snoozed thread voids its undo, and the notice goes with it; so does the 5 s timer for a new one.
        triage.pin(b)
        assertNull(undo.notice)
        triage.unpin(a, null)
        rowsLeave()
        assertEquals("Unpinned thread", undo.notice!!.words)
        timers.toList().forEach { it() }
        assertNull(undo.notice)
    }
}
