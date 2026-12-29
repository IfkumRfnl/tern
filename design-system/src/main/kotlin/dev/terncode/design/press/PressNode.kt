package dev.terncode.design.press

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class PressElement(val state: Color, val look: PressLook) : ModifierNodeElement<PressNode>() {
    override fun create() = PressNode(state, look)

    override fun update(node: PressNode) {
        node.state = state
        node.look = look
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "press"
    }
}

/**
 * `.tap::after` of the prototype. The finger is watched here and not through an interaction source, because
 * `clickable` waits up to 100 ms before it reports a press inside a scrolling list. The first step of the fade is drawn
 * in the very next frame; scrolling, leaving the bounds or a long press let it fade out again.
 */
internal class PressNode(var state: Color, var look: PressLook) :
    Modifier.Node(), PointerInputModifierNode, DrawModifierNode {
    private var pointer: PointerId? = null
    private var level = 0f
    private var fade: Job? = null
    private var uneven: Path? = null
    private var unevenFor = Size.Unspecified
    override val shouldAutoInvalidate get() = false

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass == PointerEventPass.Main && pointer == null) {
            // A nested control has consumed the down by now: then this one is not pressed.
            val down = pointerEvent.changes.firstOrNull { it.changedToDown() } ?: return
            pointer = down.id
            fadeTo(1f)
        } else if (pass == PointerEventPass.Final) {
            val id = pointer ?: return
            val change = pointerEvent.changes.firstOrNull { it.id == id }
            val gone = change == null || !change.pressed
            // The down itself is consumed by the click that belongs to this overlay.
            val taken = change != null && change.previousPressed && change.isConsumed
            if (gone || taken || isOutside(change.position, bounds)) release()
        }
    }

    override fun onCancelPointerInput() = release()

    override fun onDetach() {
        pointer = null
        level = 0f
    }

    private fun isOutside(p: Offset, size: IntSize): Boolean {
        val touch = with(requireDensity()) { 48.dp.toPx() }
        val dx = maxOf(0f, (touch - size.width) / 2)
        val dy = maxOf(0f, (touch - size.height) / 2)
        return p.x < -dx || p.y < -dy || p.x > size.width + dx || p.y > size.height + dy
    }

    private fun release() {
        if (pointer == null) return
        pointer = null
        fadeTo(0f)
    }

    private fun fadeTo(target: Float) {
        fade?.cancel()
        val still = coroutineScope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f
        if (still) {
            set(target)
            return
        }
        val from = level
        set(between(from, target, FIRST_STEP_NS))
        fade = coroutineScope.launch {
            val t0 = withFrameNanos { it } - FIRST_STEP_NS
            while (level != target) withFrameNanos { set(between(from, target, it - t0)) }
        }
    }

    private fun between(from: Float, to: Float, elapsed: Long): Float {
        val t = (elapsed / (Motion.PRESS_MS * 1e6f)).coerceIn(0f, 1f)
        return if (t >= 1f) to else from + (to - from) * Motion.pressEase.transform(t)
    }

    private fun set(v: Float) {
        if (v == level) return
        level = v
        invalidateDraw()
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (level <= 0f) return
        val inset = look.inset.toPx()
        val insetY = look.insetY.toPx()
        val area = Size(size.width - 2 * inset, size.height - 2 * insetY)
        val alpha = look.alpha * level
        if (look.radius == look.endRadius) {
            drawRoundRect(state, Offset(inset, insetY), area, CornerRadius(look.radius.toPx()), alpha = alpha)
        } else {
            drawPath(unevenPath(look.radius.toPx(), look.endRadius.toPx()), state, alpha)
        }
    }

    private fun ContentDrawScope.unevenPath(start: Float, end: Float): Path {
        uneven?.let { if (unevenFor == size) return it }
        val s = CornerRadius(start)
        val e = CornerRadius(end)
        return Path().apply { addRoundRect(RoundRect(0f, 0f, size.width, size.height, s, e, e, s)) }.also {
            uneven = it
            unevenFor = size
        }
    }

    private companion object {
        /** One frame at 120 Hz. */
        const val FIRST_STEP_NS = 8_333_333L
    }
}
