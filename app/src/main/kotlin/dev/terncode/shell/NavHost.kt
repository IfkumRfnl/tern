package dev.terncode.shell

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Easing
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.page.LocalPaneWidth
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline
import dev.terncode.nav.BackEntry
import dev.terncode.nav.BackMotion
import dev.terncode.nav.BackStack
import dev.terncode.nav.Destination
import dev.terncode.nav.ScreenPose
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val HeldRadius = 32.dp

/**
 * Draws the stack. Screens stay composed while they are on it and are placed only while they can be seen, so going back
 * shows the one below as it was left. Motion is layer properties only.
 */
@Composable
internal fun NavHost(theme: Theme, stack: BackStack<Destination>, state: PaneState, screen: @Composable (Destination) -> Unit) {
    val scope = rememberCoroutineScope()
    val moves = remember(stack, scope) { Moves(stack, scope) }
    val panes = state.panes
    Box(Modifier.fillMaxSize().clipToBounds().drawWithContent {
        drawContent()
        if (panes.wide) lines(theme, state)
    }) {
        if (panes.wide) Nothing(theme, panes)
        val entries = stack.entries
        for (i in entries.indices) {
            val entry = entries[i]
            key(entry.id) {
                if (i > 0) LaunchedEffect(entry) { moves.enter(entry) }
                val pane = state.of(entry)
                Box(
                    Modifier
                        .pane(pane)
                        .placedIf { state.isVisible(stack.entries.indexOf(entry)) }
                        .layout { m, c ->
                            moves.width = pane.width.toFloat()
                            val p = m.measure(c)
                            layout(p.width, p.height) { p.place(0, 0) }
                        }
                        .pose(theme, moves, entry, { panes.wide }) { panes.wide && stack.entries.firstOrNull() === entry }
                        .blockedIf(stack.isLeaving(entry)),
                ) { CompositionLocalProvider(LocalPaneWidth provides pane.width) { screen(entry.value) } }
            }
        }
    }
    PredictiveBackHandler(enabled = stack.canPop) { events ->
        try {
            events.collect { moves.held(it) }
            moves.back()
        } catch (e: CancellationException) {
            moves.cancelled()
            throw e
        }
    }
}

private fun Modifier.pane(pane: Pane): Modifier = layout { m, c ->
    val p = m.measure(Constraints.fixed(minOf(pane.width, c.maxWidth), c.maxHeight))
    layout(c.maxWidth, c.maxHeight) { p.place(pane.x, 0) }
}

/** Between the panes. */
private fun DrawScope.lines(theme: Theme, state: PaneState) {
    val panes = state.panes
    val w = hairline()
    drawRect(theme.stroke.subtle, Offset(panes.list - w, 0f), Size(w, size.height))
    val tools = panes.of(2, beside = true)
    if (state.hasTools()) drawRect(theme.stroke.subtle, Offset(tools.x - w, 0f), Size(w, size.height))
}

/** Beside the inbox while nothing is open. */
@Composable
private fun Nothing(theme: Theme, panes: Panes) = Box(Modifier.pane(panes.of(1, beside = false)), Alignment.Center) {
    Text("Choose a thread", Type.bodyM, theme.text.tertiary)
}

/** Not placed means not drawn, not touched and not there for a screen reader; it keeps its state. */
private fun Modifier.placedIf(visible: () -> Boolean): Modifier = layout { m, c ->
    val p = m.measure(c)
    layout(p.width, p.height) { if (visible()) p.place(0, 0) }
}

/** On its way out a screen takes no more touches. */
private fun Modifier.blockedIf(leaving: Boolean): Modifier = if (!leaving) this else pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}

private fun <T> Modifier.pose(theme: Theme, moves: Moves<T>, entry: BackEntry<T>, isWide: () -> Boolean, isList: () -> Boolean): Modifier = graphicsLayer {
    val p = moves.pose(entry)
    translationX = p.x + if (isWide()) 0f else moves.under(entry)
    scaleX = p.scale
    scaleY = p.scale
    alpha = p.alpha
    val held = p.scale != 1f
    clip = held
    if (held) shape = RoundedCornerShape(HeldRadius)
}.drawWithContent {
    drawContent()
    // What the screen above leaves uncovered is dark until the gesture is done.
    val dim = if (isList()) 0f else moves.dimOver(entry)
    if (dim > 0f) drawRect(theme.bg.scrim, alpha = dim)
    if (moves.pose(entry).scale != 1f) {
        val w = hairline()
        val r = CornerRadius(HeldRadius.toPx())
        drawRoundRect(theme.stroke.strong, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), r, Stroke(w))
    }
}

/** Positions of the screens that move. */
@Stable
internal class Moves<T>(private val stack: BackStack<T>, private val scope: CoroutineScope) {
    var width = 1f
    private val poses = mutableStateMapOf<Int, ScreenPose>()
    private val jobs = HashMap<Int, Job>()
    private var startX by mutableStateOf<Float?>(null)

    /** A new screen is at its starting point in the first frame that draws it. */
    fun pose(e: BackEntry<T>): ScreenPose =
        poses[e.id] ?: if (e.settled || e.inPlace || stack.entries.firstOrNull() === e) BackMotion.Rest else BackMotion.aside(width)

    /** How dark the screen below a moving one is. */
    fun dimOver(e: BackEntry<T>): Float {
        val i = stack.entries.indexOf(e)
        return stack.entries.getOrNull(i + 1)?.let { poses[it.id]?.dim } ?: 0f
    }

    /** What the movement of the screen above does to this one. */
    fun under(e: BackEntry<T>): Float {
        val above = stack.entries.getOrNull(stack.entries.indexOf(e) + 1) ?: return 0f
        return if (above.inPlace || above.settled) 0f else BackMotion.under(pose(above).x, width)
    }

    suspend fun enter(e: BackEntry<T>) {
        if (e.settled || stack.isLeaving(e)) return
        if (e.inPlace) {
            delay(BackMotion.IN_PLACE_MS.toLong())
            if (!stack.isLeaving(e)) e.settled = true
            return
        }
        run(e, BackMotion.Front, BackMotion.ENTER_MS) { if (!stack.isLeaving(e)) e.settled = true }?.join()
    }

    fun held(event: BackEventCompat) {
        val e = stack.top
        val x0 = startX ?: event.touchX.also { startX = it }
        jobs.remove(e.id)?.cancel()
        e.settled = false
        poses[e.id] = BackMotion.held(event.touchX - x0, width)
    }

    /** The gesture was let go, or a back without one (button, key). */
    fun back() {
        val gesture = startX != null
        startX = null
        val e = stack.pop() ?: return
        val to = if (gesture) BackMotion.thrown(pose(e), width) else BackMotion.aside(width)
        run(e, to, BackMotion.LEAVE_MS) {
            poses.remove(e.id)
            stack.gone(e)
        }
    }

    fun cancelled() {
        startX = null
        val e = stack.top
        if (e.settled) return
        run(e, BackMotion.Rest, BackMotion.ENTER_MS) {
            poses.remove(e.id)
            e.settled = true
        }
    }

    /** From wherever it is now. */
    private fun run(e: BackEntry<T>, to: ScreenPose, ms: Int, done: () -> Unit): Job? {
        jobs.remove(e.id)?.cancel()
        val from = pose(e)
        return scope.launch {
            tween(ms, Motion.ease) { poses[e.id] = from.towards(to, it) }
            jobs.remove(e.id)
            done()
        }.also { if (it.isActive) jobs[e.id] = it }
    }
}

/** One frame at 120 Hz: a motion has already done this much in the first frame it is seen. */
private const val LEAD_NS = 8_333_333L

private suspend fun tween(ms: Int, ease: Easing, step: (Float) -> Unit) {
    if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return step(1f)
    var t0 = 0L
    var t = 0f
    while (t < 1f) withFrameNanos { now ->
        if (t0 == 0L) t0 = now - LEAD_NS
        t = ((now - t0) / (ms * 1e6f)).coerceAtMost(1f)
        step(if (t >= 1f) 1f else ease.transform(t))
    }
}
