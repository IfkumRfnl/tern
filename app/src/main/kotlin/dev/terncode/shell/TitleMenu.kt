// Which actions a thread's own menu has follows T3 Code apps/mobile/src/features/threads (threadTitleActions) at bd8b92385
// (MIT, see NOTICE).
package dev.terncode.shell

import android.content.Context
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.canSnooze
import dev.terncode.feature.inbox.settle.Triage
import dev.terncode.feature.inbox.snoozeItems
import dev.terncode.feature.inbox.sync.ShellRows

/**
 * Pin, Snooze and Settle of the open thread as it stands now: Wake for a snoozed one, Un-settle for a settled one. None
 * for an archived thread, a helper's, or a copy that has moved; null while the list does not know the thread. [leave]
 * goes back to the list before what takes the thread out of sight, so its row slides off there.
 */
internal fun AppModel.titleActions(key: ThreadKey, at: Rect, context: Context, leave: () -> Unit): List<MenuItem>? {
    val inbox = phone?.backend?.inbox ?: return null
    val shell = inbox.shell(key) ?: return null
    if (!ShellRows.isListed(shell) || ShellRows.movedTo(shell) != null) return emptyList()
    val row = inbox.row(key) ?: return null
    val triage = Triage(inbox)
    return buildList {
        add(if (row.place.pinned) MenuItem.Action("Unpin", Icons.Pin) { triage.unpin(key, row.place.memo) } else MenuItem.Action("Pin", Icons.Pin) { triage.pin(key) })
        if (row.bucket != Bucket.Snoozed && row.canSnooze) add(MenuItem.Action("Snooze", Icons.Clock) {
            val times = snoozeItems(snoozes(key.environmentId), context, overlays ?: return@Action) { until ->
                leave()
                triage.snooze(key, until)
            }
            overlays?.openMenu(at, times, MenuPlace(head = "Snooze until"))
        })
        add(when (row.bucket) {
            Bucket.Snoozed -> MenuItem.Action("Wake", Icons.Clock) { triage.wake(key) }
            Bucket.Settled -> MenuItem.Action("Un-settle", Icons.Undo) { triage.unsettle(key) }
            else -> MenuItem.Action("Settle", Icons.Check) {
                leave()
                triage.settle(key, row.place.memo)
            }
        })
    }
}
