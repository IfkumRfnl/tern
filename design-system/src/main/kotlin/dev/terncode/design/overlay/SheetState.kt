package dev.terncode.design.overlay

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.overlay.SheetRules.Goal
import dev.terncode.design.tokens.Motion
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

enum class SheetRest { Half, Full }

/**
 * Position and motion of one sheet. [y] is how many pixels it is below fully open; it is read only in layer and draw
 * blocks, so moving the sheet composes and measures nothing. Every motion starts from the current position and speed.
 */
@Stable
class SheetState internal constructor(
    val label: String,
    val full: Boolean,
    private val owner: Overlays,
    private val onClosed: () -> Unit,
    internal val content: @Composable (SheetState) -> Unit,
    private val halfHint: Dp = 0.dp,
    private val kept: Boolean = false,
    /** The whole screen, edge to edge, on the page's ground: a viewer that a pull down still closes. */
    val cover: Boolean = false,
) : Layer() {
    private var waiting by mutableStateOf(kept)
    override val hidden: Boolean get() = waiting

    /** On screen, or on its way there. */
    val shown: Boolean get() = !waiting && !closing
    private var stage by mutableIntStateOf(if (kept) 0 else PARTS)
    private var preparing: Job? = null

    internal var y by mutableFloatStateOf(0f)
        private set

    /** Written in layout, read in the same frame's draw. */
    internal var height by mutableFloatStateOf(0f)
        private set
    private var half by mutableFloatStateOf(0f)
    private var halfHeight = 0f

    /** Pixels per dp, for the few distances the rules need. */
    internal var density = 1f
    var rest by mutableStateOf(SheetRest.Half)
        private set

    private val runner = Runner(owner.scope)
    private var motion: SpringMotion? = null
    private var speed = 0f
    private var elapsed = LEAD_NS
    private var raw = 0f
    private var dragging = false

    internal val dim: Float get() = SheetRules.dim(y, height, half)
    private val restAt: Float get() = if (rest == SheetRest.Full) 0f else half

    /**
     * Whether [part] (1 to 8) of a prepared sheet may be composed: one more with every idle frame, all of them in the
     * second frame when it is shown early. Always true for a sheet that was simply opened.
     */
    fun reached(part: Int): Boolean = stage >= part

    internal fun prepare() {
        preparing = owner.scope.launch { while (stage < PARTS) withFrameNanos { stage++ } }
    }

    /** The sheet's first frame shows little more than its edge: what is in it can wait for the next one. */
    private fun finishParts() {
        if (stage == PARTS) return
        preparing?.cancel()
        owner.scope.launch {
            withFrameNanos { }
            withFrameNanos { stage = PARTS }
        }
    }

    /** Opens a prepared sheet at its half rest, or turns round one that is closing. */
    fun show() {
        if (!waiting) {
            if (closing) {
                closing = false
                springTo(restAt, speed)
            }
            return
        }
        waiting = false
        elapsed = LEAD_NS
        when {
            height == 0f -> open()
            runner.still -> y = restAt
            else -> {
                y = height
                springTo(restAt, 0f)
                // The frame of the tap is already the first one of the way up.
                motion?.let { y = it.position(LEAD_NS / 1e9f) }
            }
        }
        finishParts()
    }

    /** A prepared sheet is not needed any more. */
    fun discard() {
        preparing?.cancel()
        runner.stop()
        owner.remove(this)
    }

    internal fun open() {
        // The height is known only after the first layout; until then the clock runs without a target.
        runner.run(::step)
    }

    /** From layout. The first call places the sheet one frame into its way up, in the frame that first draws it. */
    internal fun measured(h: Float) {
        if (h == height) return
        val first = height == 0f
        height = h
        if (halfHeight == 0f) halfHeight = halfHint.value * density
        half = if (full) maxOf(0f, h - if (halfHeight > 0f) halfHeight else h) else 0f
        when {
            waiting -> Unit
            first && runner.still -> y = restAt
            first -> {
                motion = SpringMotion(h, restAt, 0f).also { y = it.position(elapsed / 1e9f) }
            }
            !closing && !dragging -> refit()
        }
    }

    internal fun halfMeasured(h: Float) {
        if (h == halfHeight) return
        halfHeight = h
        if (height > 0f && full) {
            half = maxOf(0f, height - h)
            if (!closing && !dragging && !waiting) refit()
        }
    }

    private fun refit() {
        if (rest == SheetRest.Full) settle(0f) else if (full) springTo(half, speed) else settle(0f)
    }

    /** Keeps a running motion when its target is unchanged. */
    private fun settle(to: Float) {
        if (motion?.to != to) springTo(to, speed)
    }

    private fun step(ns: Long): Boolean {
        elapsed = ns
        val m = motion ?: return height == 0f
        val t = ns / 1e9f
        speed = m.velocity(t)
        y = m.position(t)
        if (closing && y >= height) return finish()
        if (!m.settled(t)) return true
        y = m.to
        speed = 0f
        motion = null
        return if (closing) finish() else false
    }

    private fun finish(): Boolean {
        motion = null
        if (kept) {
            waiting = true
            closing = false
            rest = SheetRest.Half
        } else {
            owner.remove(this)
        }
        return false
    }

    private fun springTo(to: Float, v: Float) {
        if (runner.still) {
            runner.stop()
            y = to
            motion = null
            if (closing) finish()
            return
        }
        motion = SpringMotion(y, to, v)
        runner.run(::step)
    }

    /** Opens fully or returns to half (only with two rests). */
    fun go(to: SheetRest) {
        if (closing || !full) return
        rest = to
        springTo(restAt, speed)
    }

    override fun close() {
        if (closing) return
        closing = true
        springTo(height + 12f * density, maxOf(0f, speed))
        onClosed()
    }

    internal fun dragStart() {
        if (closing || dragging) return
        dragging = true
        runner.stop()
        motion = null
        speed = 0f
        raw = if (y < 0f) y / SheetRules.RESIST else y
    }

    internal fun dragBy(delta: Float) {
        if (!dragging) return
        raw += delta
        y = SheetRules.resisted(raw)
    }

    internal fun dragEnd(velocity: Float) {
        if (!dragging) return
        dragging = false
        speed = velocity
        val goal = SheetRules.goal(y, velocity, height, half, full, rest == SheetRest.Full, 24f * density)
        when (goal) {
            Goal.Close -> close()
            Goal.Full -> rest = SheetRest.Full
            Goal.Half -> rest = SheetRest.Half
        }
        if (goal != Goal.Close) springTo(restAt, velocity)
    }

    /** A list inside the sheet gives back what it did not scroll. Returns what the sheet used. */
    internal fun nestedUp(delta: Float): Float {
        if (!dragging) return 0f
        val used = maxOf(delta, restAt - raw).coerceAtMost(0f)
        dragBy(used)
        return used
    }

    internal fun nestedDown(delta: Float): Float {
        if (closing) return 0f
        dragStart()
        dragBy(delta)
        return delta
    }

    internal val isDragging get() = dragging

    /** The sheet gives a little under the back gesture, so it is clear what back will close. */
    override fun backMoved(progress: Float) {
        if (dragging || closing || waiting || height == 0f) return
        runner.stop()
        motion = null
        speed = 0f
        y = restAt + BACK_GIVE * (height - restAt) * Motion.ease.transform(progress.coerceIn(0f, 1f))
    }

    override fun backCancelled() {
        if (!closing && !dragging) springTo(restAt, 0f)
    }

    private companion object {
        const val BACK_GIVE = 0.15f
        const val PARTS = 8
    }
}
