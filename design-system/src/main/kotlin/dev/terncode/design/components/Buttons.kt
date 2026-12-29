package dev.terncode.design.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.guard
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

enum class ButtonKind { Secondary, Primary, Danger, Quiet }

/** `.btn`. [small] is 40 dp high with a 48 dp touch area. [guarded] shows it at 45% and ignores taps (requests, 250 ms). */
@Composable
fun Button(
    theme: Theme,
    text: String,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Secondary,
    icon: IconShape? = null,
    small: Boolean = false,
    enabled: Boolean = true,
    guarded: Boolean = false,
    onClick: () -> Unit,
) {
    val ink = kind.ink(theme, enabled)
    Row(
        modifier
            .guard(guarded)
            .tap(theme, ButtonPress, enabled = enabled && !guarded, onClick = onClick)
            .surface(kind.fill(theme, enabled), kind.edge(theme, enabled), Radius.bar)
            .defaultMinSize(minHeight = if (small) 40.dp else Space.touch)
            .padding(horizontal = if (small) 17.dp else 21.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, ink, size = 18.dp)
        Text(text, Type.labelL, ink, maxLines = 1)
    }
}

private val ButtonPress = PressLook(radius = Radius.bar)

private fun ButtonKind.ink(t: Theme, enabled: Boolean): Color = when {
    !enabled -> t.text.tertiary
    this == ButtonKind.Primary -> t.accent.onFill
    this == ButtonKind.Danger -> t.status.dangerText
    else -> t.text.primary
}

private fun ButtonKind.fill(t: Theme, enabled: Boolean): Color = when {
    !enabled -> t.bg.track
    this == ButtonKind.Primary -> t.accent.fill
    else -> Color.Transparent
}

private fun ButtonKind.edge(t: Theme, enabled: Boolean): Color = when {
    !enabled -> t.stroke.subtle
    this == ButtonKind.Primary || this == ButtonKind.Quiet -> Color.Transparent
    else -> t.stroke.strong
}

/** `.ib`: 48 dp, an overlay of 40. [label] is what a screen reader says. */
@Composable
fun IconButton(
    theme: Theme,
    icon: IconShape,
    label: String,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    color: Color = theme.text.secondary,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(Space.touch)
            .tap(theme, PressLook.IconButton, onLongClick = onLongClick, onClick = onClick)
            .semantics { contentDescription = label },
        Alignment.Center,
    ) { Icon(icon, color, size = size) }
}
