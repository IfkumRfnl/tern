// After T3 Code apps/mobile/src/features/threads/threadGroupActions.ts, thread-list-items.tsx (the heading's menu, "Add to
// group") and client-runtime state/threadSettled.ts (why a thread cannot be snoozed) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox

import androidx.compose.ui.geometry.Rect
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.ask
import dev.terncode.design.page.confirm
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.RowGroup
import dev.terncode.feature.inbox.model.canSnooze
import dev.terncode.feature.inbox.model.groupNameOf
import dev.terncode.feature.inbox.row.groupSnoozes
import dev.terncode.feature.inbox.select.SelectLead
import dev.terncode.feature.inbox.select.Selecting
import dev.terncode.feature.inbox.settle.Triage
import java.util.UUID

/** What can be done to a thread group from its heading, and to a thread's place in one from the thread's menu. */
internal class GroupActions(
    private val source: InboxSource,
    private val host: InboxHost,
    private val overlays: Overlays,
    private val triage: Triage,
    private val selecting: () -> Selecting?,
    private val snoozeItems: (environmentId: String, snooze: (Long) -> Unit) -> List<MenuItem>,
) {
    /** For its threads in this section: Wake, Reopen or Settle all of them. */
    fun primary(head: GroupHead) = when (head.bucket) {
        Bucket.Snoozed, Bucket.Settled -> triage.group(head.key, head.members) { unsettleAll(it) }
        else -> triage.group(head.key, head.members) { settleAll(it) }
    }

    fun snoozeMenu(head: GroupHead, at: Rect, up: Boolean) {
        head.members.firstOrNull { !it.canSnooze }?.let { return overlays.toast(whyNot(it)) }
        val items = snoozeItems(head.members.first().key.environmentId) { until -> triage.group(head.key, head.members) { snoozeAll(it, until) } }
        overlays.openMenu(at, items, MenuPlace(up = up, head = "Snooze group until"))
    }

    fun menu(head: GroupHead, at: Rect) {
        val rows = head.members
        val items = buildList {
            selecting()?.let { s -> add(MenuItem.Action("Select", lead = SelectLead) { s.startWith(rows) }) }
            // Pinning takes a thread out of Snoozed and Settled, so those offer no pin.
            if (head.bucket != Bucket.Snoozed && head.bucket != Bucket.Settled) {
                // Any pinned thread of the group brings it back to the top: the ones the list hides too.
                val pinned = if (rows.any { it.place.pinned }) all(head.group.id).filter { it.place.pinned } else emptyList()
                add(if (pinned.isNotEmpty()) MenuItem.Action("Unpin group", Icons.Pin) { triage.unpinAll(pinned) } else MenuItem.Action("Pin group", Icons.Pin) { triage.pinAll(rows) })
            }
            when (head.bucket) {
                Bucket.Snoozed -> add(MenuItem.Action("Wake group", Icons.Clock) { primary(head) })
                Bucket.Settled -> add(MenuItem.Action("Reopen group", Icons.Undo) { primary(head) })
                else -> add(MenuItem.Action("Settle group", Icons.Check) { primary(head) })
            }
            if (head.bucket != Bucket.Snoozed) add(MenuItem.Action("Snooze group", Icons.Clock, dimmed = !groupSnoozes(head)) { snoozeMenu(head, at, up = false) })
            add(MenuItem.Line)
            add(MenuItem.Action("Edit group", Icons.Pencil) { edit(head.group) })
            add(MenuItem.Action("Ungroup threads", Icons.Layers, danger = true) { ungroup(head.group) })
        }
        overlays.openMenu(at, items, MenuPlace(head = head.group.name.take(34)))
    }

    private fun all(groupId: String): List<InboxRow> = source.state.value.sections.flatMap { it.rows }.filter { it.marks.group?.id == groupId }

    private fun mayChange(groupId: String): Boolean = all(groupId).all { host.mayChange(it.key.environmentId) }.also { if (!it) overlays.toast("This connection cannot change threads.") }

    private fun edit(group: RowGroup) {
        if (!mayChange(group.id)) return
        overlays.openGroupSheet(group) { next -> if (next != group) source.dispatch(InboxAction.EditGroup(group, next)) }
    }

    private fun ungroup(group: RowGroup) {
        if (!mayChange(group.id)) return
        overlays.confirm("Ungroup ${group.name}?", "Threads stay in their current lists.", "Ungroup threads") { source.dispatch(InboxAction.EditGroup(group, null)) }
    }

    /** A thread's part of it: "Add to group", or "Move to group" and "Remove from group". Only where groups are on. */
    fun threadItems(row: InboxRow, at: Rect): List<MenuItem> {
        val state = source.state.value
        if (row.key.environmentId !in state.groupsOn || !host.mayChange(row.key.environmentId)) return emptyList()
        val own = row.marks.group
        val others = state.groups.filter { it.id != own?.id }
        return buildList {
            if (others.isEmpty()) add(MenuItem.Action(if (own == null) "Add to group…" else "Move to new group…", Icons.Layers) { create(row) })
            else add(MenuItem.Action(if (own == null) "Add to group" else "Move to group", Icons.Layers) {
                val choices = others.map { g -> MenuItem.Action(g.name) { join(row, g) } } + MenuItem.Line + MenuItem.Action("New group…", Icons.Plus) { create(row) }
                overlays.openMenu(at, choices, MenuPlace(head = if (own == null) "Add to group" else "Move to group"))
            })
            if (own != null) add(MenuItem.Action("Remove from group", Icons.Close) { source.dispatch(InboxAction.SetGroup(row.key, null, own)) })
        }
    }

    private fun join(row: InboxRow, group: RowGroup) {
        if (row.marks.group?.id != group.id) source.dispatch(InboxAction.SetGroup(row.key, group, row.marks.group))
    }

    /** The name of a group that is offered joins it. */
    private fun create(row: InboxRow) = overlays.ask("New group", "Group name", "Create", about = "Threads in a group list together, also across projects and machines.") { typed ->
        val name = groupNameOf(typed) ?: return@ask
        join(row, source.state.value.groups.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: RowGroup(UUID.randomUUID().toString(), name))
    }

    private fun whyNot(row: InboxRow): String = when {
        row.request != null || row.bucket == Bucket.NeedsYou -> "This thread is waiting on you. Respond to the pending request before snoozing it."
        else -> "This thread is still starting a turn. Try again once it's running."
    }
}
