package dev.terncode.design.overlay

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.terncode.design.components.Text
import dev.terncode.design.components.drawSurface
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Marks the part of a two-rest sheet that shows at the half rest (the grab handle is added). */
fun Modifier.sheetHalf(state: SheetState): Modifier =
    onSizeChanged { state.halfMeasured(it.height + (GRAB + EDGE).value * state.density) }

/** `.sh`: title and an optional control at the end. */
@Composable
fun SheetHeader(theme: Theme, title: String, end: (@Composable RowScope.() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Type.titleM, theme.text.primary, Modifier.weight(1f).semantics { heading() }, maxLines = 1)
        if (end != null) end()
    }
}

@Composable
internal fun SheetLayer(theme: Theme, state: SheetState) {
    Box(Modifier.fillMaxSize()) {
        if (!state.hidden) Scrim(theme, state)
        val status = WindowInsets.statusBars
        Box(
            Modifier
                .layout { m, c -> placeSheet(state, m, c, if (state.cover) 0 else status.getTop(this) + 64.dp.roundToPx()) }
                .sheetDrag(state)
                .sheetSemantics(state),
        ) {
            SheetBody(theme, state)
            // On its way out it takes no more taps.
            if (state.closing) Spacer(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { } })
        }
    }
}

/** A sheet that waits is not there for a screen reader either. */
@Composable
private fun Modifier.sheetSemantics(state: SheetState): Modifier = if (state.hidden) {
    clearAndSetSemantics { }
} else {
    semantics {
        paneTitle = state.label
        dismiss { state.close(); true }
    }
}

/**
 * The room under a sheet's last row: the gesture bar or [min], and with [keyboard] the keyboard (for a sheet with a text
 * field). Read in layout, so no keyboard frame composes anything. The sheet itself does not follow the keyboard: one
 * that was up when it opened used to lay the whole sheet out again with every frame of its way down.
 */
@Composable
fun Modifier.sheetBottom(min: Dp = 0.dp, keyboard: Boolean = false): Modifier {
    val bars = WindowInsets.navigationBars
    val ime = WindowInsets.ime
    return layout { m, c ->
        val edge = min.roundToPx()
        val typed = if (keyboard) ime.getBottom(this) else 0
        val below = maxOf(edge, bars.getBottom(this), if (typed > 0) typed + edge else 0)
        val p = m.measure(c.offset(vertical = -below))
        layout(p.width, p.height + below) { p.place(0, 0) }
    }
}

@Composable
private fun SheetBody(theme: Theme, state: SheetState) {
    if (state.cover) return Box(Modifier.fillMaxSize().drawBehind { drawRect(theme.bg.base) }) { state.content(state) }
    val fill = theme.bg.overlay
    val edge = theme.stroke.subtle
    val handle = theme.stroke.strong
    Column(
        (if (state.full) Modifier.fillMaxSize() else Modifier.fillMaxWidth()).drawBehind {
            // Longer than the sheet: pulled past its top there is no gap below.
            drawSurface(fill, edge, Radius.card.toPx(), area = Size(size.width, size.height + 80.dp.toPx()))
            val w = 32.dp.toPx()
            val h = 4.dp.toPx()
            drawRoundRect(handle, Offset((size.width - w) / 2, EDGE.toPx() + (GRAB.toPx() - h) / 2), Size(w, h), CornerRadius(h / 2))
        }.padding(start = EDGE, top = EDGE, end = EDGE),
    ) {
        Spacer(Modifier.height(GRAB))
        state.content(state)
    }
}

@Composable
private fun Scrim(theme: Theme, state: SheetState) {
    val color = theme.bg.scrim
    val taps = if (state.closing) {
        Modifier
    } else {
        Modifier
            .pointerInput(state) { detectTapGestures { state.close() } }
            .semantics {
                contentDescription = "Close"
                onClick { state.close(); true }
            }
    }
    Spacer(
        Modifier.fillMaxSize().then(taps).drawBehind {
            val dim = state.dim
            if (dim > 0f) drawRect(color, alpha = dim)
        },
    )
}

/** Full width up to a tablet's, bottom, at most [top] below the top edge. Moving it is one layer property. */
private fun MeasureScope.placeSheet(state: SheetState, m: Measurable, c: Constraints, top: Int): MeasureResult {
    val max = (c.maxHeight - top).coerceAtLeast(0)
    state.density = density
    val w = minOf(c.maxWidth, 640.dp.roundToPx())
    val p = m.measure(Constraints(w, w, if (state.full) max else 0, max))
    state.measured(p.height.toFloat())
    return layout(c.maxWidth, c.maxHeight) {
        // A sheet that waits stands below the screen: it is drawn ahead too, and no touch can reach it.
        p.placeWithLayer((c.maxWidth - w) / 2, c.maxHeight - p.height) {
            translationY = if (state.hidden) p.height + AWAY.toPx() else state.y
        }
    }
}

@Composable
private fun Modifier.sheetDrag(state: SheetState): Modifier {
    val nested = remember(state) { SheetScroll(state) }
    return nestedScroll(nested).draggable(
        rememberDraggableState { state.dragBy(it) },
        Orientation.Vertical,
        enabled = !state.closing,
        onDragStarted = { state.dragStart() },
        onDragStopped = { state.dragEnd(it) },
    )
}

/** A list at its top hands the drag to the sheet and takes it back on the way up. */
private class SheetScroll(private val state: SheetState) : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y < 0f) Offset(0f, state.nestedUp(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f) Offset(0f, state.nestedDown(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (!state.isDragging) return Velocity.Zero
        state.dragEnd(available.y)
        return available
    }
}

private val GRAB = 20.dp
private val AWAY = 160.dp

/** The border takes room in the prototype, so content starts inside it. */
private val EDGE = 1.dp
