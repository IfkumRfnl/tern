// After T3 apps/mobile/src/features/threads/ThreadListSelectionBar.tsx (`useThreadListSelection`) and
// apps/mobile/src/features/home/useThreadListActions.ts (`confirmDeleteThreads`) at ec4afc4a9 (#49756). MIT, see NOTICE.
package dev.terncode.feature.inbox.select

import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.confirm
import dev.terncode.feature.inbox.list.InboxListState
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.settle.Triage

/**
 * The selection of the home list: a row menu's "Select" or the filter menu's "Select threads" starts it, a tap on a row
 * picks it, Back or the bar's × ends it, and so does every action of the bar. Of the main thread.
 */
@Stable
internal class Selecting(
    private val list: InboxListState,
    private val triage: Triage,
    private val overlays: Overlays,
    /** The snooze times for threads of a machine, then what to do with the one picked. */
    private val snoozeItems: (environmentId: String, snooze: (Long) -> Unit) -> List<MenuItem>,
    private val tick: () -> Unit = {},
) {
    var selection by mutableStateOf(Selection.Idle)
        private set

    val active: Boolean get() = selection.active

    /** The thread rows of the list as it stands, folded shelves left out (T3's visible threads). */
    private val visible: List<InboxRow> by derivedStateOf { list.items.flatMap { it.threads } }
    private val visibleKeys: List<ThreadKey> by derivedStateOf { visible.map { it.key } }

    /** Only the threads still in the list count (T3 prunes the selection as rows leave). */
    val plan: BulkPlan by derivedStateOf {
        val s = selection
        planBulk(if (s.active && s.count > 0) visible.filter { s.has(it.key) } else emptyList())
    }

    val allSelected: Boolean by derivedStateOf { selection.allSelected(visibleKeys) }
    val anyVisible: Boolean get() = visible.isNotEmpty()

    fun start(first: InboxRow? = null) {
        tick()
        selection = Selection.enter(first?.key)
    }

    fun cancel() {
        selection = Selection.Idle
    }

    fun toggle(row: InboxRow) {
        if (!active) return
        tick()
        selection = selection.prune(visibleKeys.toHashSet()).toggle(row.key)
    }

    /** A tap on a group's heading: its threads, all picked or none. */
    fun toggleGroup(rows: List<InboxRow>) {
        if (!active) return
        tick()
        selection = selection.prune(visibleKeys.toHashSet()).toggleSome(rows.map { it.key })
    }

    /** "Select" from a group's menu: the selection starts with its threads. */
    fun startWith(rows: List<InboxRow>) {
        tick()
        selection = Selection.enter().toggleSome(rows.map { it.key })
    }

    fun toggleAll() {
        if (!active) return
        tick()
        selection = selection.toggleAll(visibleKeys)
    }

    /** The rows that left the list leave the selection. */
    fun prune(keys: List<ThreadKey>) {
        if (active) selection = selection.prune(keys.toHashSet())
    }

    fun settle() = act(plan.settle, triage::settleAll)

    fun unsettle() = act(plan.unsettle, triage::unsettleAll)

    fun wake() = act(plan.wake, triage::unsettleAll)

    fun pin() = act(plan.pin, triage::pinAll)

    fun unpin() = act(plan.unpin, triage::unpinAll)

    fun regenerate() = act(plan.regenerate, triage::regenerateAll)

    fun markUnread() = act(plan.markUnread, triage::markUnreadAll)

    fun archive() = act(plan.archive, triage::archiveAll)

    /** T3's "Snooze until", with the times of the first thread's machine (T3 `snoozeEnvironmentId`). */
    fun snoozeMenu(at: Rect) {
        val targets = plan.snooze
        val first = targets.firstOrNull() ?: return
        val items = snoozeItems(first.key.environmentId) { until -> act(targets) { triage.snoozeAll(it, until) } }
        overlays.openMenu(at, items, MenuPlace(up = true, head = "Snooze until"))
    }

    /** T3 asks first, and there is no undo. Cancel leaves the selection as it was. */
    fun delete() {
        val targets = plan.delete
        val count = targets.size
        if (count == 0) return
        val title = if (count == 1) "Delete thread?" else "Delete $count threads?"
        val about = if (count == 1) "“${targets[0].title}” will be permanently deleted, including its terminal history."
        else "These $count threads will be permanently deleted, including their terminal history."
        overlays.confirm(title, about, "Delete") { act(targets, triage::deleteAll) }
    }

    /** Every action ends the selection first (T3 `cancelSelection` then the action). */
    private inline fun act(targets: List<InboxRow>, run: (List<InboxRow>) -> Unit) {
        if (targets.isEmpty()) return
        cancel()
        run(targets)
    }
}
