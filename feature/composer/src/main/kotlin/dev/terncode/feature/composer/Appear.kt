package dev.terncode.feature.composer

import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animate
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * `fadeIn` of the prototype: 150 ms from [dx], [dy], again whenever [round] changes. The first frame that shows it is one
 * frame into the fade, so nothing waits for it. Not [visible] means composed and measured but not placed: not drawn, not
 * touched, not read. A layer only while it moves.
 */
internal fun Modifier.appear(
    visible: Boolean = true,
    round: Any? = null,
    dx: Dp = 0.dp,
    dy: Dp = 0.dp,
): Modifier = this then AppearElement(visible, round, dx, dy)

private data class AppearElement(val visible: Boolean, val round: Any?, val dx: Dp, val dy: Dp) : ModifierNodeElement<AppearNode>() {
    override fun create() = AppearNode(visible, round, dx, dy)

    override fun update(node: AppearNode) = node.set(visible, round, dx, dy)

    override fun InspectorInfo.inspectableProperties() {
        name = "appear"
    }
}

private class AppearNode(private var visible: Boolean, private var round: Any?, private var dx: Dp, private var dy: Dp) :
    Modifier.Node(), LayoutModifierNode {
    private var level = 1f
    private var job: Job? = null

    override fun onAttach() {
        if (visible) start()
    }

    fun set(visible: Boolean, round: Any?, dx: Dp, dy: Dp) {
        val again = visible && (!this.visible || round != this.round)
        val moved = visible != this.visible
        this.visible = visible
        this.round = round
        this.dx = dx
        this.dy = dy
        if (again) start()
        if (moved) invalidatePlacement()
    }

    private fun start() {
        job?.cancel()
        if (coroutineScope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            level = 1f
            return
        }
        level = Motion.ease.transform(LEAD_MS / Motion.FADE_MS)
        job = coroutineScope.launch {
            animate(level, 1f, animationSpec = tween(Motion.FADE_MS - LEAD_MS.toInt(), easing = Motion.ease)) { v, _ ->
                level = v
                invalidatePlacement()
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val p = measurable.measure(constraints)
        return layout(p.width, p.height) {
            when {
                !visible -> Unit
                level >= 1f -> p.place(0, 0)
                else -> p.placeWithLayer(0, 0) {
                    alpha = level
                    translationX = (1f - level) * dx.toPx()
                    translationY = (1f - level) * dy.toPx()
                }
            }
        }
    }

    private companion object {
        const val LEAD_MS = 8.333f
    }
}
