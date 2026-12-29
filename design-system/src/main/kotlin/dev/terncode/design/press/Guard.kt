package dev.terncode.design.press

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import dev.terncode.design.tokens.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** `.guardable`: 45% while [on], faded over 150 ms. Has a layer only while it is not fully opaque. */
fun Modifier.guard(on: Boolean): Modifier = this then GuardElement(on)

private data class GuardElement(val on: Boolean) : ModifierNodeElement<GuardNode>() {
    override fun create() = GuardNode(on)
    override fun update(node: GuardNode) = node.set(on)

    override fun InspectorInfo.inspectableProperties() {
        name = "guard"
    }
}

private class GuardNode(private var on: Boolean) : Modifier.Node(), LayoutModifierNode {
    private var level = target()
    private var job: Job? = null

    private fun target() = if (on) 0.45f else 1f

    fun set(now: Boolean) {
        if (on == now) return
        on = now
        job?.cancel()
        job = coroutineScope.launch {
            animate(level, target(), animationSpec = tween(Motion.FADE_MS, easing = Motion.pressEase)) { v, _ ->
                level = v
                invalidatePlacement()
            }
        }
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val p = measurable.measure(constraints)
        return layout(p.width, p.height) {
            if (level >= 1f) p.place(0, 0) else p.placeWithLayer(0, 0) { alpha = level }
        }
    }
}
