package dev.terncode.design.press

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.PressAlpha
import dev.terncode.design.tokens.Theme

/** The shape and strength of the press overlay. */
data class PressLook(
    val radius: Dp = 0.dp,
    /** Radius of the end corners, for the halves of a split chip. */
    val endRadius: Dp = radius,
    /** The overlay may be smaller than the touch area (icon buttons). */
    val inset: Dp = 0.dp,
    val insetY: Dp = inset,
    val alpha: Float = PressAlpha.ROW,
) {
    companion object {
        val Row = PressLook()
        val IconButton = PressLook(radius = 20.dp, inset = 4.dp, alpha = PressAlpha.ICON)
    }
}

/**
 * A tap target: overlay in the frame after the finger lands (no wait inside scrolling lists), click on release,
 * keyboard, focus ring, role and label. The touch area is at least 48 dp even where the drawing is smaller.
 */
fun Modifier.tap(
    theme: Theme,
    look: PressLook = PressLook.Row,
    enabled: Boolean = true,
    role: Role = Role.Button,
    label: String? = null,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier {
    val click = if (onLongClick == null) {
        clickable(null, null, enabled, label, role, onClick)
    } else {
        combinedClickable(null, null, enabled, label, role, onLongClick = onLongClick, onClick = onClick)
    }
    return click.withFeedback(theme, look, enabled)
}

/** The ring surrounds the whole target. Only the press overlay goes inside the caller's modifiers. */
private fun Modifier.withFeedback(theme: Theme, look: PressLook, enabled: Boolean): Modifier =
    Modifier.focusRing(theme, look).then(this).press(theme.bg.state, look, enabled)

/** One of a group, for example a segment. */
fun Modifier.tapSelectable(
    theme: Theme,
    selected: Boolean,
    look: PressLook,
    enabled: Boolean = true,
    role: Role = Role.RadioButton,
    onClick: () -> Unit,
): Modifier = selectable(selected, null, null, enabled, role, onClick).withFeedback(theme, look, enabled)

/** On or off. */
fun Modifier.tapToggle(
    theme: Theme,
    checked: Boolean,
    look: PressLook,
    enabled: Boolean = true,
    role: Role = Role.Switch,
    onChange: (Boolean) -> Unit,
): Modifier = toggleable(checked, null, null, enabled, role, onChange).withFeedback(theme, look, enabled)

/** Only the overlay; it watches the finger and consumes nothing. */
fun Modifier.press(state: Color, look: PressLook, enabled: Boolean = true): Modifier =
    if (enabled) this then PressElement(state, look) else this
