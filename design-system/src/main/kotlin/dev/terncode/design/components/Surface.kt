package dev.terncode.design.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.hairline

/**
 * Flat fill with a hairline edge, drawn in two calls and without a clip. Only a change of colour redraws it; nothing
 * is composed or measured again. Transparent parts cost nothing.
 */
fun Modifier.surface(fill: Color, stroke: Color = Color.Transparent, radius: Dp = 0.dp): Modifier =
    this then SurfaceElement(fill, stroke, radius)

private data class SurfaceElement(val fill: Color, val stroke: Color, val radius: Dp) :
    ModifierNodeElement<SurfaceNode>() {
    override fun create() = SurfaceNode(fill, stroke, radius)

    override fun update(node: SurfaceNode) {
        node.fill = fill
        node.stroke = stroke
        node.radius = radius
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "surface"
    }
}

private class SurfaceNode(var fill: Color, var stroke: Color, var radius: Dp) : Modifier.Node(), DrawModifierNode {
    override val shouldAutoInvalidate get() = false

    override fun ContentDrawScope.draw() {
        drawSurface(fill, stroke, radius.toPx())
        drawContent()
    }
}

/** [radius] in pixels, limited to half of the height as in CSS. */
fun DrawScope.drawSurface(
    fill: Color,
    stroke: Color,
    radius: Float,
    topLeft: Offset = Offset.Zero,
    area: Size = size,
) {
    val r = minOf(radius, area.minDimension / 2)
    if (fill.alpha > 0f) drawRoundRect(fill, topLeft, area, CornerRadius(r))
    if (stroke.alpha > 0f) {
        val w = hairline()
        drawRoundRect(
            stroke,
            Offset(topLeft.x + w / 2, topLeft.y + w / 2),
            Size(area.width - w, area.height - w),
            CornerRadius((r - w / 2).coerceAtLeast(0f)),
            Stroke(w),
        )
    }
}
