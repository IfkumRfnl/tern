package dev.terncode.design.icons

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.registerOnLayoutRectChanged
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * The glyph of the app, and with [flying] the one working signal (NOTES.md 3). One that [glides] holds its wings still after
 * every two beats, as terns do, each for as long as it likes: then no frame is asked for. Each time [hello] changes it flaps a little. It always ends a
 * beat before it rests. The wings beat in the draw phase only:
 * no composition, no layout. Nothing runs while it is outside the window, detached, stopped with its window, or while
 * the system asks for no motion. The stroke does not scale with the glyph (`non-scaling-stroke`).
 */
@Composable
fun Tern(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
    flying: Boolean = false,
    glides: Boolean = false,
    hello: Int = 0,
    stroke: Dp = 1.5.dp,
    label: String? = null,
) {
    val named = if (label == null) modifier else modifier.semantics { contentDescription = label }
    Spacer(named.size(size).then(TernElement(color, flying, glides, hello, stroke)))
}

private data class TernElement(val color: Color, val flying: Boolean, val glides: Boolean, val hello: Int, val stroke: Dp) : ModifierNodeElement<TernNode>() {
    override fun create() = TernNode(color, flying, glides, hello, stroke)

    override fun update(node: TernNode) {
        node.color = color
        node.stroke = stroke
        node.fly(flying, glides, hello)
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "tern"
    }
}

private class TernNode(var color: Color, private var flying: Boolean, private var glides: Boolean, private var hello: Int, var stroke: Dp) : Modifier.Node(), DrawModifierNode {
    private val path = Path()
    private var wings = 1f
    private var drawn = -1

    /** Quick beats still to come. */
    private var flaps = if (hello > 0) HELLO else 0

    /** How far a wing tip is above the hinge, in pixels. Known after the first draw. */
    private var tip = 1f
    private var pen = Stroke()
    private var visible = false
    private var job: Job? = null
    private var watch: DelegatableNode.RegistrationHandle? = null
    override val shouldAutoInvalidate get() = false

    override fun onAttach() {
        watch = registerOnLayoutRectChanged(WATCH_MS, WATCH_MS) { rect ->
            visible = rect.fractionVisibleInWindow() > 0f
            drive()
        }
    }

    override fun onDetach() {
        watch?.unregister()
        watch = null
        job = null // cancelled with the node's scope
        visible = false
    }

    fun fly(on: Boolean, gliding: Boolean, greeting: Int) {
        flying = on
        glides = gliding
        if (greeting != hello) {
            hello = greeting
            flaps = HELLO
        }
        drive()
    }

    private fun drive() {
        if (!visible) {
            job?.cancel()
            job = null
            wings = 1f
        } else if (job == null && isAttached && (flying || flaps > 0)) {
            job = coroutineScope.launch {
                run()
                job = null
            }
        }
    }

    private fun rest() {
        if (wings != 1f) {
            wings = 1f
            invalidateDraw()
        }
    }

    private suspend fun run() {
        val scale = coroutineScope.coroutineContext[MotionDurationScale]
        fun moves() = scale?.scaleFactor != 0f
        var beats = 0
        // No two of a flock beat together.
        if (glides && flaps == 0) delay(Random.nextLong(START_MS))
        while (flying || flaps > 0) {
            if (!moves()) {
                flaps = 0
                rest()
                if (flying) snapshotFlow(::moves).first { it }
            } else if (flaps > 0) {
                beat(QUICK)
                flaps--
            } else {
                beat(1f)
                if (glides && ++beats % BEATS == 0) delay(Random.nextLong(GLIDE_MS, 2 * GLIDE_MS))
            }
        }
        rest()
    }

    /** One beat, down and up. Asks for a frame about 60 times a second and redraws only when a wing tip has moved by a quarter of a pixel. */
    private suspend fun beat(speed: Float) {
        val start = withFrameNanos { it }
        while (true) {
            val at = ((withFrameNanos { it } - start) * speed).toLong()
            if (at >= TernBeat.NANOS) return
            wings = TernBeat.wings(at)
            val step = (wings * tip * 4f).toInt()
            if (step != drawn) {
                drawn = step
                invalidateDraw()
            }
            delay(TICK_MS)
        }
    }

    override fun ContentDrawScope.draw() {
        val k = size.width / 24f
        tip = (HINGE - TIP) * k
        val p = path
        p.rewind()
        fun y(v: Float) = (HINGE + (v - HINGE) * wings) * k
        p.moveTo(1.5f * k, y(6f))
        p.cubicTo(7f * k, y(5f), 10.5f * k, y(7.25f), 12f * k, y(HINGE))
        p.moveTo(22.5f * k, y(6f))
        p.cubicTo(17f * k, y(5f), 13.5f * k, y(7.25f), 12f * k, y(HINGE))
        val w = stroke.toPx()
        if (pen.width != w) pen = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round)
        drawPath(p, color, style = pen)
        drawLine(color, Offset(12f * k, HINGE * k), Offset(12f * k, 19.5f * k), w, StrokeCap.Round)
        drawContent()
    }

    private companion object {
        const val HINGE = 12.25f
        const val TIP = 5f
        const val WATCH_MS = 100L
        const val HELLO = 3
        const val QUICK = 3f
        const val BEATS = 2
        const val GLIDE_MS = 1_100L
        const val START_MS = 900L

        /** Skips one vsync of two at 120 Hz. */
        const val TICK_MS = 9L
    }
}

/** `@keyframes beat{0%,18%{scaleY(1)}100%{scaleY(.3)}}`, 0.9 s, ease-in-out per keyframe, alternating. */
internal object TernBeat {
    private const val HALF_NS = 900_000_000L
    const val NANOS = 2 * HALF_NS
    private val ease = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

    fun wings(nanos: Long): Float {
        val t = nanos.mod(2 * HALF_NS)
        val p = (if (t < HALF_NS) t else 2 * HALF_NS - t) / HALF_NS.toFloat()
        return if (p <= 0.18f) 1f else 1f - 0.7f * ease.transform((p - 0.18f) / 0.82f)
    }
}
