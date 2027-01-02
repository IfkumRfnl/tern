package dev.terncode.feature.inbox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.Stable
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.SwipeAct
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UnsentTask
import dev.terncode.feature.inbox.model.canSnooze
import dev.terncode.feature.inbox.row.BadgeKind
import dev.terncode.feature.inbox.row.RowHandler
import dev.terncode.feature.inbox.select.SelectLead
import dev.terncode.feature.inbox.settle.Triage

/**
 * What a row can do: taps, buttons, the swipe's buttons and the long-press menu. Settling and the rest go through
 * [Triage], as T3's list does them (`useThreadListActions.ts`, `thread-list-v2-items.tsx`); [tick] is the light haptic.
 */
@Stable
internal class RowActions(
    private val source: InboxSource,
    private val host: InboxHost,
    private val overlays: Overlays,
    private val context: Context,
    tick: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) : RowHandler {
    private val taps = RowTaps()
    val triage = Triage(source, tick = tick)

    /** The selection of the list (T3 #49756); set by the screen. Its row menus start it with "Select". */
    var selecting: dev.terncode.feature.inbox.select.Selecting? = null

    /** Not from the search's results, which are another list. */
    var selectable: () -> Boolean = { true }

    private val groups = GroupActions(source, host, overlays, triage, { selecting?.takeIf { selectable() } }, ::snoozeItems)

    override fun open(row: InboxRow) = host.open(InboxTarget.Thread(row.key))

    override fun allow(row: InboxRow) = answered(row, allow = true)

    override fun deny(row: InboxRow) = answered(row, allow = false)

    override fun badge(row: InboxRow, kind: BadgeKind) = host.open(InboxTarget.Badge(row.key, kind))

    override fun answer(row: InboxRow): RowAnswer = taps.answer(row)

    /** The row says at once that the answer is on its way, and keeps its height. What becomes of it is the source's word: every tap gets one. */
    private fun answered(row: InboxRow, allow: Boolean) {
        val request = row.request ?: return
        val tap = taps.tap(row, allow) ?: return
        source.dispatch(if (allow) InboxAction.Allow(row.key, request, tap) else InboxAction.Deny(row.key, request, tap))
    }

    /** T3 `resolveThreadListV2SwipeActions`: Wake a snoozed row, Un-settle a settled one, else Settle. */
    override fun primary(row: InboxRow) = when (row.bucket) {
        Bucket.Snoozed -> triage.wake(row.key)
        Bucket.Settled -> triage.unsettle(row.key)
        else -> triage.settle(row.key, row.place.memo)
    }

    override fun snoozeMenu(row: InboxRow, at: Rect) = snoozeMenu(row, at, up = true)

    override fun swiped(row: InboxRow, act: SwipeAct, at: Rect) = when (act) {
        SwipeAct.Settle -> primary(row)
        SwipeAct.Snooze -> snoozeMenu(row, at)
        SwipeAct.Pin -> if (row.place.pinned) triage.unpin(row.key, row.place.memo) else triage.pin(row.key)
        SwipeAct.Copy -> copyLink(row)
        SwipeAct.Unread -> source.dispatch(InboxAction.MarkUnread(row.key, true))
    }

    private fun snoozeMenu(row: InboxRow, at: Rect, up: Boolean) {
        overlays.openMenu(at, snoozeItems(row.key.environmentId) { triage.snooze(row.key, it, was(row)) }, MenuPlace(up = up, head = "Snooze until"))
    }

    /** T3's "Snooze until" for threads of [environmentId]; [snooze] gets the time picked. */
    fun snoozeItems(environmentId: String, snooze: (Long) -> Unit): List<MenuItem> = snoozeItems(host.snoozes(environmentId), context, overlays, clock, snooze)

    private fun was(row: InboxRow) = if (row.bucket == Bucket.Snoozed) row.time.snoozedUntil else 0

    override fun openUnsent(task: UnsentTask) =
        host.open(task.threadId?.let { InboxTarget.Thread(ThreadKey(task.environmentId, it)) } ?: InboxTarget.NewThread(task.project))

    /** T3 `usePendingTaskListActions`: Delete for a queued thread, Discard for a draft; both ask first, then the row leaves. */
    override fun unsentMenu(task: UnsentTask, at: Rect) {
        overlays.openMenu(at, listOf(MenuItem.Action(if (task.isDraft) "Discard" else "Delete", Icons.Trash, danger = true) { removeUnsent(task, at) }), MenuPlace(head = task.title.take(34)))
    }

    override fun removeUnsent(task: UnsentTask, at: Rect) {
        val title = task.title.take(40)
        val items = listOf(
            MenuItem.Action(if (task.isDraft) "Discard" else "Delete", Icons.Trash, if (task.isDraft) "“$title” will be removed." else "“$title” has not been sent yet and will be removed from the outbox.", danger = true) {
                triage.discardUnsent(task.key)
            },
            MenuItem.Action("Cancel", Icons.Close) { },
        )
        overlays.openMenu(at, items, MenuPlace(head = if (task.isDraft) "Discard draft?" else "Delete pending task?"))
    }

    override fun groupPrimary(head: GroupHead) = groups.primary(head)

    override fun groupSnoozeMenu(head: GroupHead, at: Rect) = groups.snoozeMenu(head, at, up = true)

    override fun groupMenu(head: GroupHead, at: Rect) = groups.menu(head, at)

    override fun menu(row: InboxRow, at: Rect) {
        overlays.openMenu(at, menuItems(row, at), MenuPlace(head = row.title.take(34)))
    }

    /** T3's row menu (`thread-list-items.tsx` at bd8b92385): what is done most stands first, the rest under More. */
    private fun menuItems(row: InboxRow, at: Rect): List<MenuItem> = buildList {
        val key = row.key
        when (row.bucket) {
            Bucket.Snoozed -> {
                add(item("Wake", Icons.Clock) { triage.wake(key) })
                add(item("Settle", Icons.Check) { triage.settle(key, row.place.memo) })
            }
            Bucket.Settled -> add(item("Un-settle", Icons.Undo) { triage.unsettle(key) })
            else -> add(item("Settle", Icons.Check) { triage.settle(key, row.place.memo) })
        }
        if (row.bucket != Bucket.Snoozed && row.canSnooze) add(item("Snooze", Icons.Clock) { snoozeMenu(row, at, up = false) })
        add(if (row.place.pinned) item("Unpin", Icons.Pin) { triage.unpin(key, row.place.memo) } else item("Pin", Icons.Pin) { triage.pin(key) })
        selecting?.takeIf { selectable() }?.let { s -> add(MenuItem.Action("Select", lead = SelectLead) { s.start(row) }) }
        row.status?.takeIf { it.kind == RowStatusKind.Woke }?.let { woke -> add(item("Dismiss Woke", Icons.Check) { source.dispatch(InboxAction.Visit(key, woke.since)) }) }
        val own = host.threadMenu(key, at, context)
        own.rename?.let(::add)
        add(under("More", Icons.More, at, moreItems(row, at, own)))
        add(MenuItem.Line)
        add(MenuItem.Action("Delete", Icons.Trash, danger = true) { confirmDelete(row, at) })
    }

    private fun moreItems(row: InboxRow, at: Rect, own: ThreadMenu): List<MenuItem> = buildList {
        // T3 has no Mark read: opening the thread reads it.
        if (row.marks.canMarkUnread && !row.place.unread) add(item("Mark unread", Icons.Mail) { source.dispatch(InboxAction.MarkUnread(row.key, true)) })
        own.title?.let(::add)
        addAll(own.captain)
        (groups.threadItems(row, at) + own.organize).let { if (it.isNotEmpty()) add(under("Organize", Icons.Folder, at, it)) }
        if (own.handOff.isNotEmpty()) add(under("Hand off", Icons.Laptop, at, own.handOff))
        // T3's "Copy thread": its link, which T3's composers paste back as the thread's chip.
        add(item("Copy thread", Icons.Link) { copyLink(row) })
        add(item("Copy thread ID", Icons.Copy) { copy("Thread ID", row.key.threadId) })
        own.autoSettle?.let(::add)
        add(item("Archive", Icons.Archive) { archive(row) })
    }

    /** A menu under a menu's row; one item alone stands in the row's place. */
    private fun under(text: String, icon: IconShape, at: Rect, items: List<MenuItem>): MenuItem =
        items.singleOrNull() ?: item(text, icon) { overlays.openMenu(at, items, MenuPlace(head = text)) }

    /** T3 refuses while a turn runs. */
    private fun archive(row: InboxRow) {
        if (row.working) overlays.toast("This thread is working. Interrupt it first, then try again.") else triage.archive(row.key)
    }

    /** T3 asks first, and there is no undo. */
    private fun confirmDelete(row: InboxRow, at: Rect) {
        val items = listOf(
            MenuItem.Action("Delete", Icons.Trash, "“${row.title.take(40)}” goes for good, with its terminal history", danger = true) { triage.delete(row.key) },
            MenuItem.Action("Keep it", Icons.Close) { },
        )
        overlays.openMenu(at, items, MenuPlace(head = "Delete thread?"))
    }

    private fun item(text: String, icon: IconShape, run: () -> Unit) = MenuItem.Action(text, icon, onClick = run)

    private fun copyLink(row: InboxRow) = copy("Thread", host.linkOf(row.key))

    private fun copy(label: String, text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        // From Android 13 on the system says so itself.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) overlays.toast("Copied")
    }
}
