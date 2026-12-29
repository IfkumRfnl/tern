package dev.terncode.design.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tapToggle
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme

private val SwitchPress = PressLook(radius = 12.dp, inset = 4.dp, insetY = 12.dp)

/** `.switch`: 40x24 inside 48. The colour changes at once, the knob travels (draw only). [under] is what it sits on. */
@Composable
fun Toggle(
    theme: Theme,
    checked: Boolean,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    under: Color = theme.bg.raised,
    onChange: (Boolean) -> Unit,
) {
    val at = remember { Animatable(if (checked) 1f else 0f) }
    LaunchedEffect(checked) {
        val to = if (checked) 1f else 0f
        if (at.value != to) at.animateTo(to, tween(Motion.FADE_MS, easing = Motion.ease))
    }
    // Disabled is 50% opacity in the prototype; solid colours give the same pixels without a layer.
    fun ink(c: Color) = if (enabled || c.alpha == 0f) c else c.copy(alpha = 0.5f).compositeOver(under)
    val track = ink(if (checked) theme.accent.fill else theme.bg.track)
    val edge = if (checked) Color.Transparent else ink(theme.stroke.strong)
    val knob = ink(if (checked) theme.accent.onFill else theme.text.secondary)
    Spacer(
        modifier
            .size(Space.touch)
            .tapToggle(theme, checked, SwitchPress, enabled, onChange = onChange)
            .semantics { contentDescription = label }
            .drawBehind {
                val w = 40.dp.toPx()
                val h = 24.dp.toPx()
                val left = (size.width - w) / 2
                val top = (size.height - h) / 2
                drawSurface(track, edge, h / 2, Offset(left, top), Size(w, h))
                val p = if (layoutDirection == LayoutDirection.Ltr) at.value else 1f - at.value
                drawCircle(knob, 8.dp.toPx(), Offset(left + 12.dp.toPx() + p * 16.dp.toPx(), center.y))
            },
    )
}
