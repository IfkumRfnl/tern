package dev.terncode.feature.inbox.row

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Motion
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.SwipeAct
import dev.terncode.feature.inbox.model.UnsentTask
import dev.terncode.feature.inbox.settle.Dismissal
import dev.terncode.feature.inbox.settle.RowDismissals
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * T3's swipe (`thread-swipe-actions.tsx`): drag a row left and its buttons come out at the edge; let go past 42 % of them
 * and it stays open; let go past the full-swipe mark and the first button runs. An action lets the row slide off and fold
 * ([Dismissal]) before its command goes. Moving the row is drawing only: nothing is composed or measured while it slides.
 * [under]: the colour of the row itself.
 */
internal fun Modifier.swipe(row: InboxRow, ctx: RowContext, touch: RowTouch, under: Color): Modifier = this then SwipeElement(Swiped.Thread(row), ctx, touch, under)

/** A thread group's heading: its swipe acts on every thread of the group in its section. */
internal fun Modifier.swipe(head: GroupHead, ctx: RowContext, touch: RowTouch, under: Color): Modifier = this then SwipeElement(Swiped.Group(head), ctx, touch, under)

/** A new thread that was not sent: Delete or Discard. */
internal fun Modifier.swipe(task: UnsentTask, ctx: RowContext, touch: RowTouch, under: Color): Modifier = this then SwipeElement(Swiped.Unsent(task), ctx, touch, under)

/** What a swipe acts on: a thread's row, or a group's heading for all of its threads there. */
private sealed interface Swiped {
    /** Its [RowDismissals] key. */
    val key: String

    /** Changes when it comes to stand somewhere else. */
    val spot: Any

    fun buttons(): List<SwipeButton>

    /** [at]: the button in the root, for what opens a menu. */
    fun run(button: SwipeButton, h: RowHandler, at: Rect)

    data class Thread(val row: InboxRow) : Swiped {
        override val key: String get() = row.key.text
        override val spot: Any get() = row.bucket to row.place.pinned
        override fun buttons() = swipeButtons(row, RowChoices.swipes)
        override fun run(button: SwipeButton, h: RowHandler, at: Rect) = h.swiped(row, button.act, at)
    }

    data class Group(val head: GroupHead) : Swiped {
        override val key: String get() = head.key
        override val spot: Any get() = head.bucket
        override fun buttons() = swipeButtons(head)
        override fun run(button: SwipeButton, h: RowHandler, at: Rect) = if (button.act == SwipeAct.Snooze) h.groupSnoozeMenu(head, at) else h.groupPrimary(head)
    }

    data class Unsent(val task: UnsentTask) : Swiped {
        override val key: String get() = task.key
        override val spot: Any get() = Unit
        override fun buttons() = listOf(SwipeButton(if (task.isDraft) "Discard" else "Delete", Icons.Trash, primary = true, danger = true))
        override fun run(button: SwipeButton, h: RowHandler, at: Rect) = h.removeUnsent(task, at)
    }
}

private data class SwipeElement(val row: Swiped, val ctx: RowContext, val touch: RowTouch, val under: Color) : ModifierNodeElement<SwipeNode>() {
    override fun create() = SwipeNode(row, ctx, touch, under)

    override fun update(node: SwipeNode) = node.bind(row, ctx, touch, under)

    override fun InspectorInfo.inspectableProperties() {
        name = "swipe"
    }
}

private class SwipeNode(var row: Swiped, var ctx: RowContext, var touch: RowTouch, var under: Color) :
    DelegatingNode(), LayoutModifierNode, DrawModifierNode, LayoutAwareModifierNode, CompositionLocalConsumerModifierNode, Dismissal {

    /** Read in draw only: 0 or less. */
    private var dx by mutableFloatStateOf(0f)

    /** The buttons' opacity: they fade while the row leaves. */
    private var fade by mutableFloatStateOf(1f)

    /** Read in measure: how much of its height is gone. */
    private var fold by mutableFloatStateOf(0f)

    /** Read in the layer: the row after it came back elsewhere. */
    private var seen by mutableFloatStateOf(1f)
    private var pressed by mutableIntStateOf(-1)
    private var buttons = row.buttons()
    private var isOpen = false
    private var armed = false
    private var leaving = false
    private val waiting = ArrayList<() -> Unit>()
    private var motion: Job? = null
    private var unregister: (() -> Unit)? = null
    private var childHeight = 0

    init {
        delegate(SuspendingPointerInputModifierNode { gestures() })
    }

    fun bind(row: Swiped, ctx: RowContext, touch: RowTouch, under: Color) {
        val other = this.row.key != row.key
        val moved = other || this.row.spot != row.spot
        this.row = row
        this.ctx = ctx
        this.touch = touch
        this.under = under
        buttons = row.buttons()
        if (other && isAttached) register()
        if (moved) arrived(wasGone = !other && (leaving || fold > 0f))
    }

    override fun onAttach() = register()

    override fun onDetach() {
        unregister?.invoke()
        unregister = null
        rest()
    }

    override fun onReset() = rest()

    override fun onPlaced(coordinates: LayoutCoordinates) {
        touch.coordinates = coordinates
    }

    private fun register() {
        unregister?.invoke()
        unregister = RowDismissals.register(row.key, this)
    }

    /** Everything back as it was; a row that was leaving says it is done. */
    private fun rest() {
        finish()
        motion?.cancel()
        ctx.open.closed(this)
        isOpen = false
        armed = false
        leaving = false
        pressed = -1
        dx = 0f
        fade = 1f
        fold = 0f
        seen = 1f
    }

    /** In its new place: a row that left fades in once the list has moved around it. */
    private fun arrived(wasGone: Boolean) {
        rest()
        if (!wasGone) return
        seen = 0f
        motion = coroutineScope.launch {
            delay(Motion.NAV_MS.toLong())
            animate(0f, 1f, animationSpec = tween(Motion.FADE_MS, easing = Motion.ease)) { v, _ -> seen = v }
        }
    }

    // Leaving

    override fun dismiss(done: () -> Unit) {
        waiting += done
        if (leaving) return
        leaving = true
        isOpen = false
        armed = false
        pressed = -1
        ctx.open.closed(this)
        motion?.cancel()
        val width = ctx.style.width.toFloat()
        motion = coroutineScope.launch {
            val timing = tween<Float>(SwipeRules.LEAVE_MS, easing = SwipeRules.OutCubic)
            launch { animate(fade, 0f, animationSpec = timing) { v, _ -> fade = v } }
            animate(dx, min(dx, -width), animationSpec = timing) { v, _ -> dx = v }
            animate(0f, 1f, animationSpec = tween(SwipeRules.FOLD_MS, easing = SwipeRules.OutCubic)) { v, _ -> fold = v }
            finish()
            // The row goes to its new place now. If it is still here, the action did not move it: it comes back.
            delay(STILL_HERE_MS)
            comeBack()
        }
    }

    private fun finish() {
        if (waiting.isEmpty()) return
        val all = waiting.toList()
        waiting.clear()
        all.forEach { it() }
    }

    private suspend fun comeBack() {
        leaving = false
        val timing = tween<Float>(SwipeRules.FOLD_MS, easing = SwipeRules.OutCubic)
        animate(fold, 0f, animationSpec = timing) { v, _ -> fold = v }
        fade = 1f
        animate(dx, 0f, animationSpec = SwipeRules.Spring) { v, _ -> dx = min(v, 0f) }
    }

    // Measure and draw

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val p = measurable.measure(constraints)
        childHeight = p.height
        val f = fold
        val h = if (f > 0f) (p.height * (1f - f)).roundToInt() else p.height
        return layout(p.width, h) { p.placeWithLayer(0, 0) { alpha = seen } }
    }

    override fun ContentDrawScope.draw() {
        val d = dx
        val f = fold
        if (d > -0.5f && f == 0f) {
            drawContent()
            return
        }
        val visible = if (f > 0f) childHeight * (1f - f) else size.height
        // The row slides inside its own bounds and is opaque; what it uncovers is drawn where the screen has it.
        clipRect(0f, 0f, size.width, visible) {
            SwipePanel.draw(this, ctx.painter, buttons, under, Reveal(-d, full(), fade, pressed))
            translate(d, 0f) {
                drawRect(under, Offset.Zero, size)
                this@draw.drawContent()
            }
        }
    }

    // The finger

    private val density get() = ctx.style.density.density

    private fun buttonsWidth() = SwipeRules.buttons(buttons.size) * density

    private fun full() = SwipeRules.fullSwipe(SwipeRules.buttons(buttons.size), ctx.style.width / density) * density

    private suspend fun PointerInputScope.gestures() = awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        touch.down = down.position
        // The user may have chosen others in the settings while the list stood under them.
        if (!isOpen && !leaving) buttons = row.buttons()
        when {
            leaving -> down.consume()
            isOpen -> {
                down.consume()
                onOpen(down)
            }
            else -> {
                // A finger on another row closes the open one, and does nothing else.
                if (ctx.open.isOther(this@SwipeNode)) {
                    ctx.open.close()
                    down.consume()
                }
                // The row's own buttons see the down before this does.
                awaitPointerEvent(PointerEventPass.Main)
                if (fromEdge(touch, ctx, down.position.x) || touch.tookButton(down.uptimeMillis)) return@awaitEachGesture
                awaitSwipe(down, density)?.let { follow(it, wasOpen = false) }
            }
        }
    }

    /** On an open row: a button acts, the rest of the row closes it, sideways moves it, up and down scrolls the list. */
    private suspend fun AwaitPointerEventScope.onOpen(down: PointerInputChange) {
        val hit = buttonAt(ctx, buttons.size, down.position.x)
        pressed = hit
        while (true) {
            val c = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            if (c == null) {
                pressed = -1
                return
            }
            if (!c.pressed) {
                pressed = -1
                c.consume()
                if (hit >= 0) tapped(hit) else close()
                return
            }
            val d = c.position - down.position
            when (SwipeRules.start(d.x / density, d.y / density)) {
                SwipeRules.Start.Swipe -> {
                    pressed = -1
                    c.consume()
                    return follow(c, wasOpen = true)
                }
                SwipeRules.Start.NotMine -> {
                    pressed = -1
                    return close()
                }
                SwipeRules.Start.Undecided -> Unit
            }
        }
    }

    private fun tapped(i: Int) {
        val button = buttons.getOrNull(i) ?: return close()
        val slot = SwipeRules.SLOT * density
        val origin = touch.coordinates?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero
        val left = origin.x + ctx.style.width - buttonsWidth() + slot * i
        row.run(button, ctx.handler, Rect(left, origin.y, left + slot, origin.y + childHeight))
        if (!leaving) close()
    }

    private suspend fun AwaitPointerEventScope.follow(start: PointerInputChange, wasOpen: Boolean) {
        motion?.cancel()
        ctx.open.opened(this@SwipeNode) { close() }
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(start)
        val width = ctx.style.width.toFloat()
        val full = full()
        while (true) {
            val c = awaitPointerEvent().changes.firstOrNull { it.id == start.id }
            if (c == null || c.isConsumed) return release(0f, wasOpen, cancelled = true)
            tracker.addPointerInputChange(c)
            if (!c.pressed) return release(tracker.calculateVelocity().x, wasOpen, cancelled = false)
            dx = (dx + c.positionChange().x).coerceIn(-width, 0f)
            c.consume()
            setArmed(-dx >= full && buttons.firstOrNull()?.primary == true)
        }
    }

    /** T3's medium tick when a full swipe is armed; none when it is not any more. */
    private fun setArmed(now: Boolean) {
        if (armed == now) return
        armed = now
        if (now) currentValueOf(LocalHapticFeedback).performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    }

    private fun release(speed: Float, wasOpen: Boolean, cancelled: Boolean) {
        val full = armed && !cancelled
        armed = false
        if (full) return tapped(0)
        if (!cancelled && SwipeRules.staysOpen(dx / density, speed / density, SwipeRules.buttons(buttons.size), wasOpen)) {
            isOpen = true
            ctx.open.opened(this) { close() }
            settle(-buttonsWidth(), speed)
        } else {
            close(speed)
        }
    }

    private fun close(speed: Float = 0f) {
        isOpen = false
        pressed = -1
        ctx.open.closed(this)
        if (!leaving) settle(0f, speed)
    }

    /** T3's spring, which does not overshoot. */
    private fun settle(to: Float, speed: Float) {
        motion?.cancel()
        val from = dx
        motion = coroutineScope.launch {
            animate(from, to, speed, SwipeRules.Spring) { v, _ -> dx = if (to < from) v.coerceIn(to, from) else v.coerceIn(from, to) }
        }
    }

    private companion object {
        const val STILL_HERE_MS = 700L
    }
}

/** The first change of a swipe to the left, or null when the finger does something else. */
private suspend fun AwaitPointerEventScope.awaitSwipe(down: PointerInputChange, density: Float): PointerInputChange? {
    while (true) {
        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return null
        if (!c.pressed || c.isConsumed) return null
        val d = c.position - down.position
        when (SwipeRules.start(d.x / density, d.y / density)) {
            SwipeRules.Start.NotMine -> return null
            SwipeRules.Start.Swipe -> {
                if (d.x > 0f) return null
                c.consume()
                return c
            }
            // The list, which sees the event last, may have begun to scroll.
            SwipeRules.Start.Undecided -> if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) return null
        }
    }
}

/** A finger that comes down where the system's back gesture is. */
private fun fromEdge(touch: RowTouch, ctx: RowContext, x: Float): Boolean {
    val edge = SwipeRules.EDGE * ctx.style.density.density
    val at = (touch.coordinates?.takeIf { it.isAttached }?.positionInRoot()?.x ?: 0f) + x
    return at < edge || ctx.style.width - at < edge
}

/** Which of the [count] buttons at the row's end is under [x], or -1. */
private fun buttonAt(ctx: RowContext, count: Int, x: Float): Int {
    val slot = SwipeRules.SLOT * ctx.style.density.density
    val from = ctx.style.width - slot * count
    if (x < from) return -1
    return ((x - from) / slot).toInt().coerceAtMost(count - 1)
}
