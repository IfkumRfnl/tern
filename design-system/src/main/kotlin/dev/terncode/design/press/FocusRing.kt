package dev.terncode.design.press

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Theme

/** `:focus-visible`: 2 dp accent, 2 dp away. Clickables cannot be focused by touch, so it shows for keyboards only. */
internal fun Modifier.focusRing(theme: Theme, look: PressLook): Modifier =
    this then FocusRingElement(theme.accent.base, look.radius, look.insetY)

private data class FocusRingElement(val color: Color, val radius: Dp, val inset: Dp) :
    ModifierNodeElement<FocusRingNode>() {
    override fun create() = FocusRingNode(color, radius, inset)

    override fun update(node: FocusRingNode) {
        node.color = color
        node.radius = radius
        node.inset = inset
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusRing"
    }
}

private class FocusRingNode(var color: Color, var radius: Dp, var inset: Dp) :
    Modifier.Node(), FocusEventModifierNode, DrawModifierNode {
    private var focused = false

    override fun onFocusEvent(focusState: FocusState) {
        if (focused == focusState.isFocused) return
        focused = focusState.isFocused
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (!focused) return
        val w = 2.dp.toPx()
        // Rows reach the screen edge: their ring goes inside.
        val out = (if (radius == 0.dp) (-1).dp else 3.dp - inset).toPx()
        drawRoundRect(
            color,
            Offset(-out, -out),
            Size(size.width + 2 * out, size.height + 2 * out),
            CornerRadius((radius.toPx() + out).coerceAtLeast(0f)),
            Stroke(w),
        )
    }
}
