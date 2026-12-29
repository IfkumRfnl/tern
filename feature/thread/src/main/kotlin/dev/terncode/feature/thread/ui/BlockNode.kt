package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.RememberObserver
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.input.pointer.SuspendingPointerInputModifierNode
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.SemanticsModifierNode
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Motion
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.text.Drawn
import dev.terncode.feature.thread.text.Look
import kotlinx.coroutines.launch

/**
 * What an item of the list shows now. The item keeps its cell, and with it its place under a finger, while the block in it
 * is replaced; that is read only while measuring and drawing, so an update composes nothing.
 */
@Stable
internal class BlockCell(first: RBlock, private val model: ThreadModel) : RememberObserver {
    val key: BlockKey = first.key
    var block: RBlock by mutableStateOf(first, referentialEqualityPolicy())
        private set

    /** Raised when the block is drawn differently though it is the same. */
    private var round by mutableIntStateOf(0)

    /** 0 until it has faded in. */
    var fade by mutableFloatStateOf(if (model.isFresh(first.key)) 0f else 1f)

    fun show(b: RBlock) {
        if (block !== b) block = b
    }

    fun refresh() {
        round++
    }

    /** While measuring or drawing. */
    fun drawn(): Drawn? {
        round
        return model.renderer.drawn(block)
    }

    /** What ordinary composables draw a card with. */
    val look: Look? get() = model.renderer.look

    override fun onRemembered() = Unit
    override fun onForgotten() = model.forget(this)
    override fun onAbandoned() = model.forget(this)
}

/** Horizontal position of a piece of code or a table; kept while it is away, read only while drawing. */
@Stable
internal class HScroll {
    var reach = 0f
    var x by mutableFloatStateOf(0f)
        private set
    val state = ScrollableState { delta ->
        val to = (x + delta).coerceIn(0f, maxOf(0f, reach))
        (to - x).also { x = to }
    }
}

/** Draws the block of [cell] and makes the item as high as it is. [gestures]: links and the menu of the message. */
internal fun Modifier.block(model: ThreadModel, cell: BlockCell, scroll: HScroll? = null, gestures: BlockGestures? = null): Modifier =
    this then BlockElement(model, cell, scroll, gestures)

/** What the fingers and the screen reader can do with a message. */
@Stable
internal interface BlockGestures {
    fun tap(cell: BlockCell, at: Offset)

    /** Returns whether there is a menu. */
    fun hold(cell: BlockCell, at: Offset, where: LayoutCoordinates): Boolean

    /** Returns false where another item speaks for the message. */
    fun SemanticsPropertyReceiver.speak(cell: BlockCell): Boolean
}

private data class BlockElement(val model: ThreadModel, val cell: BlockCell, val scroll: HScroll?, val gestures: BlockGestures?) :
    ModifierNodeElement<BlockNode>() {
    override fun create() = BlockNode(model, cell, scroll, gestures)

    override fun update(node: BlockNode) {
        node.model = model
        node.gestures = gestures
        node.set(cell, scroll)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "block"
    }
}

private class BlockNode(var model: ThreadModel, private var cell: BlockCell, private var scroll: HScroll?, var gestures: BlockGestures?) :
    DelegatingNode(), LayoutModifierNode, DrawModifierNode, SemanticsModifierNode, LayoutAwareModifierNode, CompositionLocalConsumerModifierNode {
    private var where: LayoutCoordinates? = null

    init {
        if (gestures != null) delegate(
            SuspendingPointerInputModifierNode {
                detectTapGestures(
                    onLongPress = ::held,
                    onTap = { at -> gestures?.tap(cell, at) },
                )
            },
        )
    }

    private fun held(at: Offset) {
        val here = where ?: return
        if (gestures?.hold(cell, at, here) == true) currentValueOf(LocalHapticFeedback).performHapticFeedback(HapticFeedbackType.LongPress)
    }

    fun set(cell: BlockCell, scroll: HScroll?) {
        if (cell !== this.cell) model.selection.gone(this.cell.key)
        this.cell = cell
        this.scroll = scroll
        appear()
    }

    override fun onAttach() = appear()

    private fun appear() {
        val c = cell
        if (c.fade > 0f || !isAttached) return
        coroutineScope.launch { animate(0f, 1f, animationSpec = tween(Motion.FADE_MS, easing = Motion.ease)) { v, _ -> c.fade = v } }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        where = coordinates
        model.selection.placed(cell, coordinates)
    }

    override fun onDetach() {
        model.selection.gone(cell.key)
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val height = cell.drawn()?.height ?: 0
        val p = measurable.measure(Constraints.fixed(constraints.maxWidth, height))
        return layout(p.width, p.height) {
            val c = cell
            if (c.fade >= 1f) p.place(0, 0) else p.placeWithLayer(0, 0) {
                alpha = c.fade
                translationY = (1f - c.fade) * 4.dp.toPx()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val drawn = cell.drawn()
        if (drawn != null) {
            val s = scroll
            s?.reach = drawn.reach
            // The highlight is behind the words, as a text view's; on a card, whose ground would hide it, over them.
            val onCard = drawn.selectable?.onCard == true
            model.spoken.paint(this, cell.key, drawn)
            if (!onCard) model.selection.paint(this, cell.key, drawn)
            if (!drawn.draw(this, s?.x?.coerceAtMost(drawn.reach) ?: 0f)) model.renderer.missedRecording(cell.block)
            if (onCard) model.selection.paint(this, cell.key, drawn)
            if (model.held == cell.key.entry) held(drawn)
        }
        drawContent()
    }

    /** `[data-msg].held::after` */
    private fun ContentDrawScope.held(drawn: Drawn) {
        val x = drawn.look.gutter - 6.dp.toPx()
        drawRect(drawn.look.theme.bg.state, Offset(x, 0f), Size(size.width - 2 * x, size.height), alpha = HELD)
    }

    override fun SemanticsPropertyReceiver.applySemantics() {
        val g = gestures ?: return
        if (!with(g) { speak(cell) }) hideFromAccessibility()
    }

    private companion object {
        const val HELD = 0.06f
    }
}
