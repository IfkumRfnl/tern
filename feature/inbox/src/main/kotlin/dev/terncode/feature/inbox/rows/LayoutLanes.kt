// After T3 Code apps/mobile/src/features/settings/ThreadRowLayoutLanes.tsx at bd8b92385 (MIT, see NOTICE): touch and hold an
// item to drag it to another line or place. A tap opens the same moves as a menu, which is also what a screen reader uses.
package dev.terncode.feature.inbox.rows

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.RowItem
import dev.terncode.feature.inbox.model.RowLayout
import dev.terncode.feature.inbox.model.RowLineAt
import dev.terncode.feature.inbox.model.RowToken

/** An item where it stands: [at] counts the ones this list does not show too. */
private data class Slot(val line: RowLineAt, val at: Int)

/** Where the lifted item would land: before [before] of [line], or at its end. */
private data class Landing(val line: RowLineAt, val before: Int?)

/** One drag. The finger's way is read only where the lifted chip is placed; [landing] changes only with the place. */
@Stable
private class LaneDrag {
    // Not state: read by a drag alone, which measures once when it begins.
    var ground: LayoutCoordinates? = null
    val lanes = HashMap<RowLineAt, LayoutCoordinates>()
    val chips = HashMap<Slot, LayoutCoordinates>()

    var laneRects: Map<RowLineAt, Rect> = emptyMap()
        private set
    var chipRects: Map<Slot, Rect> = emptyMap()
        private set

    var lifted by mutableStateOf<Slot?>(null)
        private set
    var landing by mutableStateOf<Landing?>(null)
        private set
    var way by mutableStateOf(Offset.Zero)
        private set

    /** The item under [at], once everything has been measured. */
    fun begin(at: Offset): Boolean {
        val base = ground?.takeIf { it.isAttached } ?: return false
        chipRects = chips.filterValues { it.isAttached }.mapValues { base.localBoundingBoxOf(it.value, clipBounds = false) }
        laneRects = lanes.filterValues { it.isAttached }.mapValues { base.localBoundingBoxOf(it.value, clipBounds = false) }
        val slot = chipRects.entries.firstOrNull { it.value.contains(at) }?.key ?: return false
        way = Offset.Zero
        landing = null
        lifted = slot
        return true
    }

    /** True when it would land elsewhere now. */
    fun moved(layout: RowLayout, to: Offset, slop: Float): Boolean {
        way = to
        val next = lifted?.let { land(layout, it, slop) }
        if (next == landing) return false
        landing = next
        return true
    }

    fun end(): Pair<Slot, Landing>? {
        val done = lifted?.let { from -> landing?.let { from to it } }
        lifted = null
        landing = null
        return done
    }

    private fun land(layout: RowLayout, from: Slot, slop: Float): Landing? {
        val point = (chipRects[from] ?: return null).center + way
        fun distance(r: Rect) = maxOf(0f, r.top - point.y, point.y - r.bottom)
        val (line, lane) = laneRects.minByOrNull { distance(it.value) } ?: return null
        if (distance(lane) > slop) return null
        if (line == RowLineAt.Hidden && layout[from.line].getOrNull(from.at)?.item == RowItem.Title) return null
        val others = chipRects.filterKeys { it.line == line && it != from }.toList().sortedBy { it.first.at }
        val passed = others.count { (_, r) -> r.bottom <= point.y || point.y >= r.top && r.center.x < point.x }
        return Landing(line, others.getOrNull(passed)?.first?.at)
    }

    /** Where the mark stands: at the item it goes before, or after the last one; null in an empty line. */
    fun mark(): Pair<Float, Rect>? {
        val to = landing ?: return null
        to.before?.let { b -> chipRects[Slot(to.line, b)]?.let { return it.left to it } }
        return chipRects.filterKeys { it.line == to.line && it != lifted }.maxByOrNull { it.key.at }?.value?.let { it.right to it }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LayoutLanes(theme: Theme, layout: RowLayout, chooser: RowChooser, overlays: Overlays) = Column {
    val drag = remember { LaneDrag() }
    val haptics = LocalHapticFeedback.current
    val put by rememberUpdatedState(chooser::layout)
    SectionHeader(theme, "Layout", place = HeaderPlace.Group)
    Box(
        Modifier.onGloballyPositioned { drag.ground = it }
            // A layout that comes from a machine meanwhile ends the drag: its places are gone.
            .pointerInput(layout) {
                awaitEachGesture {
                    // First, so that neither the page scrolls nor the chip is tapped once it is lifted.
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    val gone = withTimeoutOrNull(HOLD_MILLIS) {
                        while (true) {
                            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
                            if (c == null || !c.pressed || (c.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        }
                        true
                    }
                    if (gone != null || !drag.begin(down.position)) return@awaitEachGesture
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    var isDropped = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                            val c = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!c.pressed) {
                                isDropped = true
                                break
                            }
                            if (drag.moved(layout, c.position - down.position, SLOP.toPx()) && drag.landing != null) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                    } finally {
                        val end = drag.end()
                        if (isDropped && end != null) {
                            val (from, to) = end
                            val next = layout.drop(from.line, from.at, to.line, to.before)
                            if (next != layout) {
                                haptics.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                put(next)
                            }
                        }
                    }
                }
            }
            .drawWithContent {
                drawContent()
                val (x, r) = drag.mark() ?: return@drawWithContent
                val w = 2.dp.toPx()
                val gap = 4.dp.toPx()
                val left = if (x == r.left) x - gap - w / 2 else x + gap - w / 2
                drawRoundRect(theme.accent.base, Offset(left, r.top), Size(w, r.height), CornerRadius(w / 2))
            },
    ) {
        CardGroup(theme) {
            Column(Modifier.padding(vertical = 6.dp)) { for (line in RowLineAt.entries) Lane(theme, layout, line, drag, chooser, overlays) }
        }
        Lifted(theme, layout, drag)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Lane(theme: Theme, layout: RowLayout, line: RowLineAt, drag: LaneDrag, chooser: RowChooser, overlays: Overlays) = Column(
    Modifier.fillMaxWidth()
        .onGloballyPositioned { drag.lanes[line] = it }
        .graphicsLayer { alpha = if (line == RowLineAt.Hidden && drag.lifted?.let { layout[it.line].getOrNull(it.at)?.item } == RowItem.Title) 0.5f else 1f }
        .drawBehind { if (drag.landing?.line == line) drawRect(theme.accent.subtle) }
        .padding(horizontal = 14.dp, vertical = 6.dp),
    Arrangement.spacedBy(6.dp),
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(line.label, Type.labelS, theme.text.secondary)
        Spacer(Modifier.weight(1f))
        if (line != RowLineAt.Hidden) Chip(theme, "Spacer", icon = Icons.Plus) { chooser.layout(layout.withSpacer(line)) }
    }
    FlowRow(Modifier.fillMaxWidth().heightIn(min = 36.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        val shown = layout[line].withIndex().filter { it.value.item != RowItem.Terminals }
        for ((i, token) in shown) {
            val slot = Slot(line, i)
            androidx.compose.runtime.key(slot, token) {
                androidx.compose.runtime.DisposableEffect(slot) { onDispose { drag.chips.remove(slot) } }
                Chip(
                    theme, token.label(),
                    Modifier.onGloballyPositioned { drag.chips[slot] = it }.graphicsLayer { alpha = if (drag.lifted == slot) 0.35f else 1f },
                    tone = toneOf(line),
                ) { change(layout, line, i, token, chooser, overlays) }
            }
        }
        if (shown.isEmpty()) Text(if (line == RowLineAt.Hidden) "Drag an item here to hide it." else "Drag an item here.", Type.bodyM, theme.text.tertiary, Modifier.padding(vertical = 8.dp))
    }
}

/** The item under the finger, over everything. Moves without being composed or laid out again. */
@Composable
private fun Lifted(theme: Theme, layout: RowLayout, drag: LaneDrag) {
    val slot = drag.lifted ?: return
    val token = layout[slot.line].getOrNull(slot.at) ?: return
    val from = drag.chipRects[slot] ?: return
    Box(
        Modifier.clearAndSetSemantics { }.graphicsLayer {
            translationX = from.left + drag.way.x
            translationY = from.top + drag.way.y
            scaleX = 1.05f
            scaleY = 1.05f
            rotationZ = -2f
        }.surface(theme.bg.raised, theme.stroke.strong, 18.dp),
    ) { Chip(theme, token.label(), tone = toneOf(slot.line)) { } }
}

private fun toneOf(line: RowLineAt) = if (line == RowLineAt.Hidden) ChipTone.Plain else ChipTone.Accent

/** T3 `activateAfterLongPress`. */
private const val HOLD_MILLIS = 300L

/** How far past the first or last line a drop still lands on it. */
private val SLOP = 48.dp
