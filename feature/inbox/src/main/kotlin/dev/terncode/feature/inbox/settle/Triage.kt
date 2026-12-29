// After T3 apps/mobile/src/features/home/useThreadListActions.ts at 2fe9f9329. MIT, see NOTICE.
// The selection's actions (settleThreads and the rest) after the same file at ec4afc4a9 (#49756).
package dev.terncode.feature.inbox.settle

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.PlaceMemo
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UndoKind
import dev.terncode.feature.inbox.model.UndoStep
import dev.terncode.feature.inbox.model.planUndo
import dev.terncode.feature.inbox.settle.ThreadUndo.Kind
import java.time.Instant

/**
 * Settle, snooze, pin and the others as T3's list does them: a light tick, the row leaves, then the command; Settle,
 * Snooze and Unpin offer an Undo that puts the thread back as it stood. [memo] is the row's own (null from the cache).
 * Of the main thread.
 */
class Triage(
    private val source: InboxSource,
    private val undo: ThreadUndo = ThreadUndo.shared,
    private val dismissals: Dismissals = RowDismissals,
    private val tick: () -> Unit = {},
) {
    fun settle(key: ThreadKey, memo: PlaceMemo?) {
        val plan = planUndo(UndoKind.Settle, memo)
        undo.invalidate(key, Kind.Pin, Kind.Snooze)
        val claim = undo.begin(Kind.Settle, key)
        leave(key, InboxAction.Settle(key)) { offer("Settled thread", claim, key, plan) }
    }

    fun unsettle(key: ThreadKey) {
        undo.invalidate(key, Kind.Settle)
        leave(key, InboxAction.MoveToRecent(key))
    }

    /** [was]: the time it was snoozed to already, else 0. Undo puts that back (T3 `planThreadUndo` at ec4afc4a9). */
    fun snooze(key: ThreadKey, until: Long, was: Long = 0) {
        val claim = undo.begin(Kind.Snooze, key)
        leave(key, InboxAction.Snooze(key, until)) { offer("Snoozed thread", claim, key, unsnooze(was)) }
    }

    private fun unsnooze(was: Long) = if (was > 0) listOf(UndoStep.Snooze(Instant.ofEpochMilli(was).toString())) else planUndo(UndoKind.Snooze, null)

    /** T3's Wake. */
    fun wake(key: ThreadKey) {
        undo.invalidate(key, Kind.Snooze)
        leave(key, InboxAction.MoveToRecent(key))
    }

    fun pin(key: ThreadKey) {
        // Pinning clears a snooze, so an older Settled or Snoozed undo would fight it.
        undo.invalidate(key, Kind.Pin, Kind.Settle, Kind.Snooze)
        leave(key, InboxAction.Pin(key, true))
    }

    fun unpin(key: ThreadKey, memo: PlaceMemo?) {
        val plan = planUndo(UndoKind.Unpin, memo)
        val claim = undo.begin(Kind.Pin, key)
        leave(key, InboxAction.Pin(key, false)) { offer("Unpinned thread", claim, key, plan) }
    }

    fun archive(key: ThreadKey) {
        undo.invalidate(key, *Kind.entries.toTypedArray())
        leave(key, InboxAction.Archive(key))
    }

    /** After the user said yes to it. */
    fun delete(key: ThreadKey) {
        undo.invalidate(key, *Kind.entries.toTypedArray())
        leave(key, InboxAction.Delete(key))
    }

    /** An Unsent row, after the user said yes: it leaves, then it is taken out (T3 withThreadDismissal). */
    fun discardUnsent(key: String) {
        tick()
        dismissals.then(key) { source.dispatch(InboxAction.DiscardUnsent(key)) }
    }

    // A selection (T3 `settleThreads` and the rest): one light tick, every command at once, no row slides off first,
    // and one notice for all: "Settled 3 threads".

    fun settleAll(rows: List<InboxRow>) = all(rows, "Settled") { row ->
        val plan = planUndo(UndoKind.Settle, row.place.memo)
        undo.invalidate(row.key, Kind.Pin, Kind.Snooze)
        val claim = undo.begin(Kind.Settle, row.key)
        source.dispatch(InboxAction.Settle(row.key))
        claim to plan
    }

    /** Un-settle a settled row, Wake a snoozed one. */
    fun unsettleAll(rows: List<InboxRow>) = all(rows, null) { row ->
        undo.invalidate(row.key, if (row.bucket == Bucket.Snoozed) Kind.Snooze else Kind.Settle)
        source.dispatch(InboxAction.MoveToRecent(row.key))
        null
    }

    /** Undo puts a thread that was snoozed already back to its earlier time (T3 `planThreadUndo` at ec4afc4a9). */
    fun snoozeAll(rows: List<InboxRow>, until: Long) = all(rows, "Snoozed") { row ->
        val plan = unsnooze(if (row.bucket == Bucket.Snoozed) row.time.snoozedUntil else 0)
        val claim = undo.begin(Kind.Snooze, row.key)
        source.dispatch(InboxAction.Snooze(row.key, until))
        claim to plan
    }

    fun pinAll(rows: List<InboxRow>) = all(rows, null) { row ->
        undo.invalidate(row.key, Kind.Pin, Kind.Settle, Kind.Snooze)
        source.dispatch(InboxAction.Pin(row.key, true))
        null
    }

    fun unpinAll(rows: List<InboxRow>) = all(rows, "Unpinned") { row ->
        val plan = planUndo(UndoKind.Unpin, row.place.memo)
        val claim = undo.begin(Kind.Pin, row.key)
        source.dispatch(InboxAction.Pin(row.key, false))
        claim to plan
    }

    fun regenerateAll(rows: List<InboxRow>) = all(rows, null) { source.dispatch(InboxAction.RegenerateTitle(it.key)); null }

    fun markUnreadAll(rows: List<InboxRow>) = all(rows, null) { source.dispatch(InboxAction.MarkUnread(it.key, true)); null }

    fun archiveAll(rows: List<InboxRow>) = all(rows, null) { row ->
        undo.invalidate(row.key, *Kind.entries.toTypedArray())
        source.dispatch(InboxAction.Archive(row.key))
        null
    }

    /** After the user said yes to it. */
    fun deleteAll(rows: List<InboxRow>) = all(rows, null) { row ->
        undo.invalidate(row.key, *Kind.entries.toTypedArray())
        source.dispatch(InboxAction.Delete(row.key))
        null
    }

    /**
     * A group's heading (T3 web's "Settle group" and the rest): one light tick, the heading slides off like a swiped row,
     * then [act] runs on the group's threads as on a selection, with one notice and one Undo for all of them.
     */
    fun group(key: String, rows: List<InboxRow>, act: Triage.(List<InboxRow>) -> Unit) {
        if (rows.isEmpty()) return
        tick()
        dismissals.then(key) { quiet { act(rows) } }
    }

    private var quiet = false

    private inline fun quiet(run: () -> Unit) {
        quiet = true
        try {
            run()
        } finally {
            quiet = false
        }
    }

    /** [one] sends the row's command and gives the undo of it, if it has one; [done] is the past of the verb, for the notice. */
    private fun all(rows: List<InboxRow>, done: String?, one: (InboxRow) -> Pair<ThreadUndo.Claim, List<UndoStep>>?) {
        if (rows.isEmpty()) return
        if (!quiet) tick()
        val undos = rows.mapNotNull { row -> one(row)?.let { Triple(row.key, it.first, it.second) } }
        if (done == null || undos.isEmpty()) return
        if (undos.size == 1) return undos[0].let { (key, claim, plan) -> offer("$done thread", claim, key, plan) }
        undo.showAll("$done ${undos.size} threads", undos.map { it.second }) { live ->
            for ((key, claim, plan) in undos) if (claim in live) source.dispatch(InboxAction.Restore(key, plan))
        }
    }

    private fun offer(words: String, claim: ThreadUndo.Claim, key: ThreadKey, plan: List<UndoStep>) =
        undo.show(words, claim) { source.dispatch(InboxAction.Restore(key, plan)) }

    private fun leave(key: ThreadKey, action: InboxAction, after: () -> Unit = {}) {
        tick()
        dismissals.then(key.text) {
            source.dispatch(action)
            after()
        }
    }
}
