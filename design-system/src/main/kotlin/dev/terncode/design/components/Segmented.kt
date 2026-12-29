package dev.terncode.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import androidx.compose.ui.unit.dp
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tapSelectable
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** [dimmed]: drawn greyed, as a choice that cannot be had; a tap still reaches the picker, which says why. */
@Immutable
class Segment(val text: String, val dimmed: Boolean = false)

enum class SegmentedSize(internal val height: Dp, val text: TextStyle) {
    Normal(42.dp, Type.labelL),

    /** Beside a label inside a settings row. */
    Small(36.dp, Type.ui(13f, 20f, 500)),
}

/** Where the segments stand, for the thumb. Written in layout, read in draw. */
private class Slots(val lefts: FloatArray, val widths: FloatArray) {
    fun left(at: Float) = between(lefts, at)
    fun width(at: Float) = between(widths, at)

    private fun between(a: FloatArray, at: Float): Float {
        val i = at.toInt().coerceIn(0, a.lastIndex)
        val next = (i + 1).coerceAtMost(a.lastIndex)
        return a[i] + (a[next] - a[i]) * (at - i)
    }

    companion object {
        /** Equal, as in the prototype, unless that would cut a word that has room when each gets what it needs. */
        fun fit(natural: IntArray, room: Int): Slots {
            val equal = room / natural.size.toFloat()
            val spare = room - natural.sum()
            val even = natural.all { it <= equal } || spare < 0
            val widths = FloatArray(natural.size) { if (even) equal else natural[it] + spare / natural.size.toFloat() }
            val lefts = FloatArray(natural.size)
            for (i in 1 until lefts.size) lefts[i] = lefts[i - 1] + widths[i - 1]
            return Slots(lefts, widths)
        }
    }
}

/** Layout only writes the state, so it does not run again because of it. */
private class SlotBox {
    private var last: Slots? = null
    var drawn by mutableStateOf<Slots?>(null)
        private set

    fun put(s: Slots) {
        if (last?.widths.contentEquals(s.widths)) return
        last = s
        drawn = s
    }
}

/**
 * `.seg`. The choice changes at once; only the thumb travels, in the draw phase, and follows a new tap from where it is.
 * [selected] -1 marks none.
 */
@Composable
fun Segmented(
    theme: Theme,
    options: List<Segment>,
    selected: Int,
    label: String,
    modifier: Modifier = Modifier,
    size: SegmentedSize = SegmentedSize.Normal,
    text: TextStyle = size.text,
    onPick: (Int) -> Unit,
) {
    val at = remember { Animatable(selected.toFloat()) }
    LaunchedEffect(selected) {
        if (at.value < 0f || selected < 0) at.snapTo(selected.toFloat())
        if (at.value != selected.toFloat()) at.animateTo(selected.toFloat(), tween(Motion.NAV_MS, easing = Motion.ease))
    }
    val box = remember { SlotBox() }
    Layout(
        content = {
            options.forEachIndexed { i, s -> Choice(theme, s, i == selected, text) { onPick(i) } }
        },
        modifier
            .selectableGroup()
            .semantics { contentDescription = label }
            .surface(theme.bg.track, theme.stroke.subtle, Radius.input)
            .drawBehind {
                val s = box.drawn ?: return@drawBehind
                if (selected < 0) return@drawBehind
                val pad = 4.dp.toPx()
                val w = s.width(at.value)
                val x = if (layoutDirection == LayoutDirection.Ltr) pad + s.left(at.value) else this.size.width - pad - s.left(at.value) - w
                drawSurface(
                    theme.bg.thumb,
                    theme.stroke.strong,
                    Radius.segment.toPx(),
                    Offset(x, pad),
                    Size(w, this.size.height - 2 * pad),
                )
            }
            .height(size.height + 8.dp)
            .padding(4.dp),
    ) { choices, c ->
        val fit = Slots.fit(IntArray(choices.size) { choices[it].maxIntrinsicWidth(c.maxHeight) }, c.maxWidth)
        box.put(fit)
        val placed = choices.mapIndexed { i, m -> m.measure(Constraints.fixed(fit.widths[i].toInt(), c.maxHeight)) }
        layout(c.maxWidth, c.maxHeight) { placed.forEachIndexed { i, p -> p.placeRelative(fit.lefts[i].roundToInt(), 0) } }
    }
}

private val ChoicePress = PressLook(radius = Radius.segment)

@Composable
private fun Choice(
    theme: Theme,
    s: Segment,
    on: Boolean,
    text: TextStyle,
    onClick: () -> Unit,
) {
    val ink = if (on) theme.text.primary else if (s.dimmed) theme.text.tertiary else theme.text.secondary
    Box(
        Modifier.tapSelectable(theme, on, ChoicePress, onClick = onClick).padding(horizontal = 4.dp),
        Alignment.Center,
    ) { Text(s.text, text, ink, maxLines = 1) }
}
