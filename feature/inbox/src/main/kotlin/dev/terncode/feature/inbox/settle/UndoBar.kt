package dev.terncode.feature.inbox.settle

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.row.SwipeRules
import kotlin.math.abs
import kotlin.math.sign

/** T3 `MOBILE_MOTION`: in 200 ms, out 150 ms; a swipe away 160 ms (`components/ui/Toast.tsx`). */
private const val ENTER_MS = 200
private const val EXIT_MS = 150
private const val SWIPE_MS = 160

private val Words = Type.labelM.copy(fontWeight = FontWeight.SemiBold)

/**
 * T3's undo notice at the bottom of the list (`ThreadUndoNotice.tsx` over `Toast.tsx`): a check, "Settled thread", Undo.
 * It slides up as it comes, fades as it goes, and a swipe to either side puts it away.
 */
@Composable
internal fun UndoBar(theme: Theme, undo: ThreadUndo, modifier: Modifier = Modifier) {
    val now = undo.notice
    var last by remember { mutableStateOf<ThreadUndo.Notice?>(null) }
    val out = remember { Animatable(1f) }
    LaunchedEffect(now) {
        if (now != null) {
            out.snapTo(1f)
            last = now
        } else if (last != null) {
            out.animateTo(0f, tween(EXIT_MS))
            last = null
        }
    }
    val shown = now ?: last ?: return
    // A new notice is a new card: it comes in by itself.
    key(shown) { UndoCard(theme, shown, undo, modifier.graphicsLayer { alpha = out.value }) }
}

@Composable
private fun UndoCard(theme: Theme, notice: ThreadUndo.Notice, undo: ThreadUndo, modifier: Modifier) {
    val enter = remember { Animatable(0f) }
    LaunchedEffect(Unit) { enter.animateTo(1f, tween(ENTER_MS, easing = SwipeRules.OutCubic)) }
    var drag by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(0f) }
    val (fling, past) = with(LocalDensity.current) { 800.dp.toPx() to 24.dp.toPx() }
    val dismiss = { if (undo.notice === notice) undo.dismiss() }
    Row(
        modifier
            .padding(horizontal = 12.dp)
            .fillMaxWidth()
            .onSizeChanged { width = it.width.toFloat() }
            .graphicsLayer {
                translationX = drag
                translationY = (1f - enter.value) * (size.height + 12.dp.toPx())
            }
            .draggable(
                rememberDraggableState { drag += it },
                Orientation.Horizontal,
                onDragStopped = { speed ->
                    val flung = abs(speed) > fling && drag * speed > 0
                    if (abs(drag) > width * 0.25f || flung) {
                        val away = sign(if (drag != 0f) drag else speed) * (width + past)
                        animate(drag, away, animationSpec = tween(SWIPE_MS)) { v, _ -> drag = v }
                        dismiss()
                    } else {
                        animate(drag, 0f, animationSpec = tween(SWIPE_MS)) { v, _ -> drag = v }
                    }
                },
            )
            .surface(theme.bg.overlay, theme.stroke.strong, 26.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                customActions = listOf(CustomAccessibilityAction("Dismiss message") { dismiss(); true })
            }
            .padding(start = 14.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CheckCircle(theme)
        Text(notice.words, Words, theme.text.primary, Modifier.weight(1f), maxLines = 2)
        Button(theme, "Undo", Modifier.defaultMinSize(minWidth = 64.dp), small = true) { undo.undo(notice) }
    }
}

/** T3's `checkmark.circle` at 20 dp, drawn from the set's check. */
@Composable
private fun CheckCircle(theme: Theme) {
    val ink = theme.accent.text
    Canvas(Modifier.size(20.dp)) {
        val stroke = 1.6.dp.toPx()
        drawCircle(ink, size.minDimension / 2 - stroke / 2, style = Stroke(stroke))
        val icon = 12.dp
        drawIcon(Icons.Check, ink, Offset((size.width - icon.toPx()) / 2, (size.height - icon.toPx()) / 2), icon)
    }
}
