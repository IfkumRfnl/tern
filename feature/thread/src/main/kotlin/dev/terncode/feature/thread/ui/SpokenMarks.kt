// The marks on the words that are read, the tap that reads from a word and the list that goes with them follow T3 Code
// apps/mobile/src/features/read-aloud/ReadAloudMarkdownText.tsx and readAloudFollow.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Motion
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.ActsBlock
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.SpokenFollow
import dev.terncode.feature.thread.model.SpokenMark
import dev.terncode.feature.thread.model.SpokenPlaces
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.text.Drawn
import dev.terncode.feature.thread.view.ReadsAloud
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The word that is read aloud, in the list: marked, kept in view, and moved by a tap. Main thread. */
@Stable
internal class SpokenMarks(private val model: ThreadModel) {
    /** The block that is read; what does not hold the word reads only this while it is drawn. */
    private var block by mutableStateOf<BlockKey?>(null)
    private var word by mutableStateOf<SpokenMark?>(null)
    private var places: SpokenPlaces? = null
    private var message: String? = null
    private val follow = SpokenFollow()
    private var move: Job? = null

    /** Of the screen that shows the list: what moves it needs its frames. */
    var scope: CoroutineScope? = null

    /** Where the line that is read lies when it is out of sight: -1 above, 1 below, else 0. */
    val away: Int by derivedStateOf { block?.let(::sideOf) ?: 0 }

    fun reads(messageId: String?, now: SpokenPlaces?) {
        if (messageId != message) follow.restart()
        message = messageId
        places = now
        if (now == null) hide()
    }

    private fun hide() {
        block = null
        word = null
        move?.cancel()
    }

    fun heard(at: IntRange?) {
        val mark = at?.let { places?.markOf(it.first, it.last + 1) }
        if (mark == null) {
            // Between two words the last one stays.
            if (at == null) hide()
            return
        }
        word = mark
        block = mark.key
        keepInView()
    }

    fun userMoved() {
        if (block == null) return
        follow.userMoved(now())
        move?.cancel()
    }

    /** Back to the word, and along with it again. */
    fun back() {
        follow.restart()
        keepInView()
    }

    /** A tap in a reply that is read: where it goes on. Null: the tap is not for it. */
    fun tapped(cell: BlockCell, at: Offset): Pair<String, Int>? {
        val id = message ?: return null
        val now = places ?: return null
        if (model.entryOf(cell.key)?.text?.messageId != id) return null
        val place = if (cell.block is TextBlock) model.selection.placeAt(cell, at) ?: return null else 0
        val from = now.tapped(cell.key, place) ?: return null
        follow.restart()
        return id to from
    }

    // Drawing

    fun paint(scope: DrawScope, key: BlockKey, drawn: Drawn) {
        if (key != block) return
        val theme = drawn.look.theme
        val ink = theme.accent.base
        val soft = ink.copy(alpha = if (theme.dark) BLOCK_DARK else BLOCK_LIGHT)
        with(scope) {
            val corner = CornerRadius(4.dp.toPx())
            val s = drawn.selectable
            if (s == null) {
                val x = drawn.look.gutter - 4.dp.toPx()
                val top = (model.cellTop(key) * drawn.look.density.density)
                drawRoundRect(soft, Offset(x, top), Size(size.width - 2 * x, size.height - top), corner)
                return
            }
            val layout = s.words.layout
            val side = 4.dp.toPx()
            drawRoundRect(soft, Offset(s.x - side, s.y), Size(minOf(layout.width.toFloat(), size.width - s.x) + 2 * side, layout.height.toFloat()), corner)
            val w = word?.takeIf { it.key == key && it.to > it.from } ?: return
            val (from, to) = s.words.shownAt(w.from, w.to)
            if (to <= from) return
            val strong = ink.copy(alpha = if (theme.dark) WORD_DARK else WORD_LIGHT)
            for (line in layout.getLineForOffset(from)..layout.getLineForOffset(to - 1)) {
                val a = layout.getPrimaryHorizontal(maxOf(from, layout.getLineStart(line)))
                val end = layout.getLineEnd(line)
                val b = if (to < end) layout.getPrimaryHorizontal(to) else if (layout.getParagraphDirection(line) > 0) layout.getLineRight(line) else layout.getLineLeft(line)
                val top = layout.getLineTop(line).toFloat()
                drawRoundRect(strong, Offset(s.x + minOf(a, b) - 1.dp.toPx(), s.y + top), Size(kotlin.math.abs(b - a) + 2.dp.toPx(), layout.getLineBottom(line) - top), corner)
            }
        }
    }

    // The list

    /** From where to where the line that is read is, in the list; null while its block is not laid out. */
    private fun line(): Pair<Float, Float>? {
        val key = block ?: return null
        val item = model.list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return null
        val s = (model.itemAt(key)?.drawn as? Drawn)?.selectable
        val w = word
        if (s == null || w == null) return item.offset.toFloat() to item.size.toFloat()
        val layout = s.words.layout
        val line = layout.getLineForOffset(s.words.shownAt(w.from, w.to).first.coerceIn(0, layout.text.length))
        return item.offset + s.y + layout.getLineTop(line) to (layout.getLineBottom(line) - layout.getLineTop(line)).toFloat()
    }

    private fun room(): Float = model.list.layoutInfo.let { (it.viewportEndOffset - it.afterContentPadding).toFloat() }

    private fun sideOf(key: BlockKey): Int {
        model.version
        val (top, height) = line() ?: return model.indexOf(key).let { i -> if (i < 0) 0 else if (i < model.list.firstVisibleItemIndex) -1 else 1 }
        return if (top + height < 0) -1 else if (top > room()) 1 else 0
    }

    private fun keepInView() {
        val scope = scope ?: return
        if (model.selection.active || model.follow.fingers > 0 || move?.isActive == true) return
        val at = line()
        if (at == null) {
            val index = block?.let(model::indexOf) ?: return
            if (index < 0 || !follow.mayJump()) return
            leaveEnd()
            move = scope.launch {
                model.list.scrollToItem(index, -(room() * SpokenFollow.TARGET).toInt())
                arrived()
            }
            return
        }
        val delta = follow.delta(at.first, at.second, room(), now())
        if (kotlin.math.abs(delta) < 1f || (if (delta > 0) !model.list.canScrollForward else !model.list.canScrollBackward)) return
        leaveEnd()
        // A finger ends it: the child, not what listens to the words.
        move = scope.launch {
            model.list.animateScrollBy(delta, tween(Motion.NAV_MS, easing = Motion.ease))
            arrived()
        }
    }

    /** The end of a thread that still grows would pull the list back. */
    private fun leaveEnd() = model.follow.moved(-1f, Float.MAX_VALUE)

    private fun arrived() {
        model.follow.opened(model.leftPixels() / (model.renderer.look?.density?.density ?: 1f))
        model.readFollow()
    }

    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        // T3's --read-aloud-block and --read-aloud-word.
        private const val BLOCK_LIGHT = 0.09f
        private const val WORD_LIGHT = 0.32f
        private const val BLOCK_DARK = 0.22f
        private const val WORD_DARK = 0.55f

        /** A reply can be read from a word chosen in it once it is whole, as it then has its button. */
        fun canRead(message: Entry, aloud: ReadsAloud?): Boolean = aloud?.isOffered == true && message.text != null && message.blocks.any { it is ActsBlock && !it.user }
    }
}

/** Follows what is read of this thread. Composes nothing: the words are read while they are drawn. */
@Composable
internal fun SpokenWords(model: ThreadModel, aloud: ReadsAloud?) {
    if (aloud == null) return
    val scope = rememberCoroutineScope()
    DisposableEffect(model) {
        model.spoken.scope = scope
        onDispose {
            model.spoken.reads(null, null)
            model.spoken.scope = null
        }
    }
    LaunchedEffect(model, aloud) {
        snapshotFlow {
            val read = aloud.reading
            // Its blocks: other ones once a fold in it opens.
            if (read == null) null else Triple(read, model.version, model.items.entries.firstOrNull { it.text?.messageId == read.messageId }?.blocks)
        }.collectLatest { now ->
            val blocks = now?.third
            if (blocks == null) return@collectLatest model.spoken.reads(null, null)
            val places = withContext(Dispatchers.Default) { SpokenPlaces(now.first.text, blocks) }
            model.spoken.reads(now.first.messageId, places)
            snapshotFlow { aloud.word }.collect { model.spoken.heard(it) }
        }
    }
}
