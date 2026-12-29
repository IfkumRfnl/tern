// After T3 apps/mobile/src/features/threads/ThreadListSelectionBar.tsx (`ThreadListSelectionBar`) at ec4afc4a9
// (#49756). MIT, see NOTICE.
package dev.terncode.feature.inbox.select

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

private val Count = Type.labelL.copy(fontWeight = FontWeight.SemiBold)
private val AllPress = PressLook(radius = 20.dp)

/**
 * T3's selection bar, where the command bar stands while selecting: × , "3 selected", Select all; then the main action
 * (Settle, or Un-settle when nothing selected can be settled), Snooze (or Wake when all are snoozed) and "…" with the rest.
 * A label carries the count only when the action applies to some of the selected threads, not all: "Pin (2)".
 */
@Composable
internal fun SelectionBar(theme: Theme, s: Selecting, overlays: Overlays, modifier: Modifier = Modifier) {
    val plan = s.plan
    val count = s.selection.count
    val snoozeAt = remember { Anchor() }
    val moreAt = remember { Anchor() }
    Column(
        modifier
            .fillMaxWidth()
            .surface(theme.bg.overlay, theme.stroke.strong, Radius.card)
            .padding(start = 8.dp, top = 4.dp, end = 12.dp, bottom = 12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(theme, Icons.Close, "Cancel selection", size = 16.dp, color = theme.text.primary) { s.cancel() }
            Text(
                if (count == 0) "Select threads" else "$count selected", Count, theme.text.primary,
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, maxLines = 1,
            )
            val all = if (s.allSelected) "Deselect all" else "Select all"
            Box(
                Modifier.heightIn(min = 40.dp).tap(theme, AllPress, enabled = s.anyVisible, label = all) { s.toggleAll() }.padding(horizontal = 10.dp),
                Alignment.Center,
            ) { Text(all, Type.labelL, if (s.anyVisible) theme.accent.text else theme.text.tertiary, maxLines = 1) }
        }
        Box(Modifier.padding(start = 4.dp, top = 4.dp, bottom = 10.dp).fillMaxWidth().height(1.dp).surface(theme.stroke.subtle))
        Row(Modifier.padding(start = 4.dp).fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            val unsettling = plan.primary == BulkPrimary.Unsettle
            val primary = if (unsettling) plan.unsettle else plan.settle
            Button(
                theme, plan.label(if (unsettling) "Un-settle" else "Settle", primary), Modifier.weight(1f), ButtonKind.Primary,
                icon = if (unsettling) Icons.Undo else Icons.Check, enabled = primary.isNotEmpty(),
            ) { if (unsettling) s.unsettle() else s.settle() }
            if (plan.secondaryWake) {
                Button(theme, plan.label("Wake", plan.wake), Modifier.weight(1f), icon = Icons.Clock, enabled = plan.wake.isNotEmpty()) { s.wake() }
            } else {
                Button(theme, plan.label("Snooze", plan.snooze), Modifier.weight(1f).anchor(snoozeAt), icon = Icons.Clock, enabled = plan.snooze.isNotEmpty()) {
                    s.snoozeMenu(snoozeAt.bounds())
                }
            }
            val more = moreItems(s, plan, snoozeAt = { moreAt.bounds() })
            Box(
                Modifier
                    .size(48.dp)
                    .anchor(moreAt)
                    .tap(theme, PressLook(radius = 24.dp), enabled = more.isNotEmpty(), label = "More actions") {
                        overlays.openMenu(moreAt.bounds(), more, MenuPlace(align = dev.terncode.design.overlay.MenuAlign.End, up = true))
                    }
                    .surface(if (more.isEmpty()) theme.bg.track else Color.Transparent, if (more.isEmpty()) theme.stroke.subtle else theme.stroke.strong, 24.dp),
                Alignment.Center,
            ) { dev.terncode.design.icons.Icon(Icons.More, if (more.isEmpty()) theme.text.tertiary else theme.text.primary, size = 18.dp) }
        }
    }
}

/** T3's "…": what the two buttons do not offer, in its order; Delete last and in red. */
private fun moreItems(s: Selecting, plan: BulkPlan, snoozeAt: () -> androidx.compose.ui.geometry.Rect): List<MenuItem> = buildList {
    if (plan.primary != BulkPrimary.Unsettle && plan.unsettle.isNotEmpty()) add(MenuItem.Action(plan.label("Un-settle", plan.unsettle), Icons.Undo) { s.unsettle() })
    if (!plan.secondaryWake && plan.wake.isNotEmpty()) add(MenuItem.Action(plan.label("Wake", plan.wake), Icons.Clock) { s.wake() })
    if (plan.secondaryWake && plan.snooze.isNotEmpty()) add(MenuItem.Action(plan.label("Snooze", plan.snooze), Icons.Clock) { s.snoozeMenu(snoozeAt()) })
    if (plan.pin.isNotEmpty()) add(MenuItem.Action(plan.label("Pin", plan.pin), Icons.Pin) { s.pin() })
    if (plan.unpin.isNotEmpty()) add(MenuItem.Action(plan.label("Unpin", plan.unpin), Icons.Pin) { s.unpin() })
    if (plan.regenerate.isNotEmpty()) add(MenuItem.Action(plan.label("Regenerate titles", plan.regenerate), Icons.Refresh) { s.regenerate() })
    if (plan.markUnread.isNotEmpty()) add(MenuItem.Action(plan.label("Mark unread", plan.markUnread), Icons.Mail) { s.markUnread() })
    if (plan.archive.isNotEmpty()) add(MenuItem.Action(plan.label("Archive", plan.archive), Icons.Archive) { s.archive() })
    if (plan.delete.isNotEmpty()) add(MenuItem.Action(plan.label("Delete", plan.delete), Icons.Trash, danger = true) { s.delete() })
}

/** T3's `checkmark.circle`, for the row menu's "Select": a circle around the set's check. */
internal val SelectLead: @Composable (Color) -> Unit = { ink ->
    Canvas(Modifier.size(20.dp)) {
        val stroke = 1.6.dp.toPx()
        drawCircle(ink, size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
        val icon = 12.dp
        drawIcon(Icons.Check, ink, Offset((size.width - icon.toPx()) / 2, (size.height - icon.toPx()) / 2), icon)
    }
}
