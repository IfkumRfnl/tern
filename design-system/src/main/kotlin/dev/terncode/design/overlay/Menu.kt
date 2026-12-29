package dev.terncode.design.overlay

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline

@Composable
internal fun MenuLayer(theme: Theme, state: MenuState) {
    val density = LocalDensity.current
    val bars = WindowInsets.systemBars
    val top = bars.getTop(density)
    val bottom = bars.getBottom(density)
    val width = state.place.width
    Box(Modifier.fillMaxSize()) {
        if (!state.closing) Outside(state)
        Column(
            Modifier
                .layout { m, c -> placeMenu(state, m, c, top, bottom) }
                .surface(theme.bg.overlay, theme.stroke.strong, Radius.card)
                .semantics {
                    paneTitle = "Menu"
                    dismiss { state.close(); true }
                }
                .verticalScroll(rememberScrollState())
                .padding(7.dp)
                .then(width?.let { Modifier.width(it - 14.dp) } ?: Modifier.width(IntrinsicSize.Max)),
        ) {
            state.place.head?.let { Head(theme, it) }
            for (item in state.items) {
                when (item) {
                    is MenuItem.Action -> ActionRow(theme, state, item)
                    MenuItem.Line -> Line(theme)
                }
            }
        }
    }
}

/** A finger that lands outside closes the menu at once and does nothing else. */
@Composable
private fun Outside(state: MenuState) {
    Spacer(
        Modifier
            .fillMaxSize()
            .pointerInput(state) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    state.close()
                }
            }
            .semantics {
                contentDescription = "Close"
                onClick { state.close(); true }
            },
    )
}

private fun MeasureScope.placeMenu(state: MenuState, m: Measurable, c: Constraints, top: Int, bottom: Int): MeasureResult {
    val margin = 24.dp.roundToPx()
    val maxWidth = (c.maxWidth - margin).coerceAtLeast(0)
    val frame = MenuFrame(c.maxWidth.toFloat(), c.maxHeight.toFloat(), density, top.toFloat(), bottom.toFloat())
    val p = m.measure(Constraints(minOf(208.dp.roundToPx(), maxWidth), maxWidth, 0, frame.tallest(state.anchor, state.place).toInt().coerceAtLeast(0)))
    val spot = frame.spot(state.anchor, p.width.toFloat(), p.height.toFloat(), state.place)
    state.opensUp = spot.up
    return layout(c.maxWidth, c.maxHeight) {
        p.placeWithLayer(spot.left.toInt(), spot.top.toInt()) {
            alpha = state.shown
            translationY = if (state.closing) 0f else (1f - state.shown) * (if (spot.up) 8.dp else (-8).dp).toPx()
        }
    }
}

@Composable
private fun Head(theme: Theme, text: String) {
    Text(text, Type.labelS, theme.text.tertiary, Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 4.dp))
}

@Composable
private fun Line(theme: Theme) {
    val color = theme.stroke.subtle
    Spacer(
        Modifier.fillMaxWidth().padding(vertical = 6.dp, horizontal = 12.dp).height(1.dp).drawBehind {
            drawRect(color, Offset.Zero, Size(size.width, hairline()))
        },
    )
}

private val SubText = Type.ui(13f, 18f, 400)
private val ItemPress = PressLook(radius = Radius.menuItem)

@Composable
private fun ActionRow(theme: Theme, state: MenuState, item: MenuItem.Action) {
    val ink = when {
        item.dimmed && !item.selected -> theme.text.tertiary
        item.danger -> theme.status.dangerText
        item.selected -> theme.accent.text
        else -> theme.text.primary
    }
    val mark = if (item.danger || item.selected || item.dimmed) ink else theme.text.secondary
    Row(
        Modifier
            .tap(theme, ItemPress) { state.pick(item) }
            .then(if (item.selected) Modifier.semantics { selected = true } else Modifier)
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .padding(start = 12.dp, top = 4.dp, end = 14.dp, bottom = 4.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        if (item.icon != null) Icon(item.icon, mark)
        item.lead?.invoke(mark)
        Column(Modifier.weight(1f).widthIn(min = 0.dp)) {
            Text(item.text, Type.menuItem, ink)
            if (item.sub != null) Text(item.sub, SubText, theme.text.tertiary)
        }
        if (item.selected) Icon(Icons.Check, ink, size = 18.dp)
    }
}
