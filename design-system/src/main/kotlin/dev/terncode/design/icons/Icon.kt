package dev.terncode.design.icons

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** One icon on a 24 grid. The path is parsed when it is first drawn and kept. [stroke] overrides the width for a size. */
@Immutable
class IconShape internal constructor(val data: String, val stroke: Float = 0f) {
    internal val path: Path by lazy(LazyThreadSafetyMode.PUBLICATION) { PathParser().parsePathString(data).toPath() }

    /** Parses the path now, for an icon that will be drawn in a frame without time for it. Any thread. */
    fun warm() {
        path
    }

    /** In grid units, as `icon()` in the prototype: thicker when drawn small. */
    internal fun width(size: Dp): Float = when {
        stroke > 0f -> stroke
        size <= 14.dp -> 2.1f
        size <= 16.dp -> 1.9f
        else -> 1.7f
    }
}

/**
 * Draw only: no painter, no bitmap, no composition of vector groups. [label] is for an icon that stands alone; inside a
 * control the control has the label. [weight] overrides the stroke, [filled] also fills (the favourite star).
 */
@Composable
fun Icon(
    shape: IconShape,
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    label: String? = null,
    weight: Float = 0f,
    filled: Boolean = false,
) {
    val named = if (label == null) modifier else modifier.semantics { contentDescription = label; role = Role.Image }
    Spacer(named.size(size).then(IconElement(shape, color, if (weight > 0f) weight else shape.width(size), filled)))
}

private data class IconElement(val shape: IconShape, val color: Color, val weight: Float, val filled: Boolean) :
    ModifierNodeElement<IconNode>() {
    override fun create() = IconNode(shape, color, weight, filled)

    override fun update(node: IconNode) {
        node.shape = shape
        node.color = color
        node.filled = filled
        node.setWeight(weight)
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "icon"
    }
}

private class IconNode(var shape: IconShape, var color: Color, weight: Float, var filled: Boolean) :
    Modifier.Node(), DrawModifierNode {
    private var style = stroke(weight)
    override val shouldAutoInvalidate get() = false

    fun setWeight(w: Float) {
        if (style.width != w) style = stroke(w)
    }

    override fun ContentDrawScope.draw() {
        val k = size.width / GRID
        withTransform({ scale(k, k, Offset.Zero) }) {
            if (filled) drawPath(shape.path, color, style = Fill)
            drawPath(shape.path, color, style = style)
        }
    }

    private companion object {
        const val GRID = 24f
        fun stroke(w: Float) = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round)
    }
}

/** The same icon inside another drawing, with its corner at [topLeft]. [size] sets the stroke, as in [Icon]. */
fun DrawScope.drawIcon(shape: IconShape, color: Color, topLeft: Offset, size: Dp, alpha: Float = 1f, filled: Boolean = false) {
    val k = size.toPx() / 24f
    withTransform({
        translate(topLeft.x, topLeft.y)
        scale(k, k, Offset.Zero)
    }) {
        if (filled) drawPath(shape.path, color, alpha)
        drawPath(shape.path, color, alpha, IconPens.of(shape.width(size)))
    }
}

/** The few stroke widths icons have. Main thread. */
private object IconPens {
    private val pens = HashMap<Float, Stroke>()

    fun of(width: Float): Stroke = pens.getOrPut(width) { Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round) }
}

/** `bars()`: how much effort, [level] of [total] bars in full colour. Decorative. */
@Composable
fun EffortBars(level: Int, total: Int, color: Color, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    Spacer(
        modifier.size(size).drawBehind {
            val k = this.size.width / 24f
            val w = 20f / total
            for (i in 0 until total) {
                val h = 5f + (i + 1) * (14f / total)
                drawRoundRect(
                    color,
                    Offset((2f + i * w + 0.8f) * k, (21f - h) * k),
                    Size((w - 1.6f) * k, h * k),
                    CornerRadius(1.2f * k),
                    alpha = if (i < level) 1f else 0.26f,
                )
            }
        },
    )
}
