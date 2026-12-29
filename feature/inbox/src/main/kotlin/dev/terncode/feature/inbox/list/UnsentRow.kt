// After T3 Code apps/mobile/src/features/threads/thread-list-v2-items.tsx (ThreadListV2PendingRow) and
// features/home/thread-dismissal.ts at 2fe9f9329. MIT, see NOTICE.
package dev.terncode.feature.inbox.list

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.UnsentTask
import dev.terncode.feature.inbox.row.RowContext
import dev.terncode.feature.inbox.row.RowTouch
import dev.terncode.feature.inbox.row.swipe

@Composable
internal fun UnsentHeader(theme: Theme, top: Boolean, modifier: Modifier) =
    SectionHeader(theme, "Unsent", modifier.fillMaxWidth(), null, if (top) HeaderPlace.ListTop else HeaderPlace.List)

/**
 * A new thread that has not reached its machine: a tap opens it (the queued thread, or the new-thread screen with the
 * draft), a long press or a swipe offers Delete or Discard, which asks first.
 */
@Composable
internal fun UnsentRow(task: UnsentTask, ctx: RowContext, modifier: Modifier) {
    val theme = ctx.theme
    val touch = remember { RowTouch() }
    val density = LocalDensity.current.density
    Column(
        modifier
            .swipe(task, ctx, touch, theme.bg.base)
            .tap(theme, PressLook.Row, label = task.title, onLongClick = { ctx.handler.unsentMenu(task, touch.anchor(density)) }) { ctx.handler.openUnsent(task) }
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(task.title, Type.bodyM, theme.text.primary, Modifier.weight(1f), maxLines = 2)
            if (task.isDraft) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(Icons.Pencil, theme.status.warning, size = 13.dp)
                Text("Draft", Type.labelS, theme.status.warning, maxLines = 1)
            }
        }
        if (!task.isDraft) Text("Sends on reconnect", Type.labelS, theme.text.tertiary, maxLines = 1)
        val machine = ctx.machines[task.environmentId]?.name?.takeIf { ctx.machines.size > 1 }
        val where = listOfNotNull(task.branch, task.project?.name?.ifEmpty { null }, machine).joinToString("  ·  ")
        if (where.isNotEmpty()) Text(where, Type.labelS, theme.text.secondary, maxLines = 1)
    }
}
