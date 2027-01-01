package dev.terncode.feature.thread.ui

import android.animation.ValueAnimator
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidatePlacement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.Glide
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The list is always laid out at its end at once; its entries are drawn [y] pixels lower than they stand, which closes
 * smoothly. So whatever comes at the end, and however often, moves the thread in one even motion, and nothing is laid
 * out for a frame of it. Main thread.
 */
@Stable
internal class Lift {
    var y by mutableFloatStateOf(0f)
        private set
    var moves by mutableStateOf(false)
        private set

    /** Farther than this nothing is laid out above the screen. */
    var most = 0f
    private val glide = Glide(STIFFNESS)
    private var at = 0L
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val entries = ArrayList<LayoutModifierNode>()

    fun holds(entry: LayoutModifierNode, on: Boolean) {
        if (on) entries += entry else entries -= entry
    }

    /** While the list is laid out: it has moved by now, and the same frame has to show the entries where they were. */
    fun push(by: Float) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        glide.add(by, most)
        y = glide.left
        // What is written during a layout is told to those who read it in the next frame, which is one too late.
        for (e in entries) e.invalidatePlacement()
        if (moves) return
        moves = true
        at = System.nanoTime()
        wake.trySend(Unit)
    }

    /** Stops where it is, for a finger that takes hold of the list. Returns how much was left. */
    fun hold(): Float {
        val left = y
        end()
        return left
    }

    private fun end() {
        glide.end()
        y = 0f
        moves = false
    }

    suspend fun run() {
        for (x in wake) while (moves) withFrameNanos { now ->
            if (!moves) return@withFrameNanos
            glide.step(Glide.seconds(now - at))
            at = now
            if (glide.isOver) end() else y = glide.left
        }
    }

    private companion object {
        /** About a third of a second to the end. */
        const val STIFFNESS = 17f
    }
}

/** An entry of the list: it follows the [Lift] and fades in when it is new. Read in placement and in the layer only. */
internal fun Modifier.appears(model: ThreadModel, cell: BlockCell): Modifier = this then AppearElement(model, cell)

private data class AppearElement(val model: ThreadModel, val cell: BlockCell) : ModifierNodeElement<AppearNode>() {
    override fun create() = AppearNode(model, cell)

    override fun update(node: AppearNode) {
        node.move(model)
        node.set(cell)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "appears"
    }
}

private class AppearNode(private var model: ThreadModel, private var cell: BlockCell) : Modifier.Node(), LayoutModifierNode, LayoutAwareModifierNode {
    fun move(next: ThreadModel) {
        if (next === model) return
        model.lift.holds(this, false)
        model = next
        model.lift.holds(this, true)
    }

    fun set(next: BlockCell) {
        if (next === cell) return
        cell = next
        appear()
    }

    override fun onAttach() {
        model.lift.holds(this, true)
        appear()
    }

    override fun onDetach() = model.lift.holds(this, false)

    private fun appear() {
        val c = cell
        if (!c.fades || !isAttached) return
        coroutineScope.launch {
            snapshotFlow { c.waits }.first { !it }
            if (!c.fades) return@launch
            animate(c.fade, 1f, animationSpec = tween(Motion.FADE_MS, easing = Motion.ease)) { v, _ -> c.fade = v }
            c.fades = false
        }
    }

    /** Where it stands, without what it is lifted. */
    override fun onPlaced(coordinates: LayoutCoordinates) {
        cell.stands = coordinates
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val p = measurable.measure(constraints)
        return layout(p.width, p.height) {
            val c = cell
            val lift = model.lift
            if (!lift.moves && !c.fades) p.place(0, 0)
            else p.placeWithLayer(0, 0) {
                translationY = lift.y
                alpha = c.fade
                // Nothing in an entry lies over something else that would show through.
                compositingStrategy = CompositingStrategy.ModulateAlpha
            }
        }
    }
}

/**
 * The line that says what goes on stays where it is while the entries glide: they come out from behind it. Its ground
 * reaches to the edge of the list, and softly into what is above.
 */
internal fun Modifier.covers(theme: Theme, model: ThreadModel, shown: () -> Float = { 1f }): Modifier = drawBehind {
    val y = model.lift.y
    if (y <= 0f) return@drawBehind
    // A line that is only coming hides nothing yet.
    val ground = theme.bg.base.copy(alpha = shown())
    val soft = SOFT.toPx()
    drawRect(ground, size = Size(size.width, size.height + BELOW.toPx()))
    drawRect(
        Brush.verticalGradient(listOf(ground.copy(alpha = 0f), ground), startY = -soft, endY = 0f), Offset(0f, -soft), Size(size.width, soft),
        alpha = (y / soft).coerceAtMost(1f),
    )
}

private val SOFT = 14.dp
private val BELOW = 400.dp
