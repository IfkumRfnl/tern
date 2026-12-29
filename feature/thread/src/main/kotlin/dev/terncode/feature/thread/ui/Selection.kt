// Selecting the text of a message in place is T3 Code's: apps/mobile/src/native/SelectableMarkdownText.tsx and
// EnrichedMarkdownText.tsx (always selectable, the platform's handles and floating bar, Copy as Markdown, Cite on a
// reply) at 678a906e (MIT, see NOTICE). Tern draws its text itself, so the handles and the bar are put over it here.
package dev.terncode.feature.thread.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Magnifier
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.Entry
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.TextRole
import dev.terncode.feature.thread.text.Drawn
import dev.terncode.feature.thread.text.Selectable
import dev.terncode.markdown.LevelKind
import java.text.BreakIterator
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** One end of a selection: a block of the message, and a place in its text. */
internal data class Spot(val part: Long, val at: Int)

/** What the selection's bar was asked for. */
internal enum class Choice { Copy, Markdown, Cite, Read, Share }

/** Where an end of the selection is drawn: [point] at the bottom of its line, in the layer over the list. */
internal class End(val point: Offset, val line: Float)

/**
 * The words chosen in one message: from [first] to [last], across its paragraphs, as T3's one selectable text per
 * message. Read while drawing, so a change redraws what it covers. Main thread.
 */
@Stable
internal class TextSelection(private val model: ThreadModel) {
    var entry by mutableStateOf<String?>(null)
        private set
    private var first by mutableStateOf(Spot(0, 0))
    private var last by mutableStateOf(Spot(0, 0))

    /** The text blocks of the message in their order, by part. */
    private var order: Map<Long, Int> = emptyMap()

    /** Text blocks on screen: their cell and where they are. */
    private val shown = HashMap<BlockKey, Pair<BlockCell, LayoutCoordinates>>()

    /** The layer the handles are in. State: the bar waits for it, as a selection's first frame has none yet. */
    var layer by mutableStateOf<LayoutCoordinates?>(null)

    /** A finger is on the list: the bar waits for it to lift, as over a text view. */
    var touching by mutableStateOf(false)

    /** -1 or 1 while a handle is held at the top or the bottom of the list, which then moves. */
    var edge by mutableIntStateOf(0)
    var dragging by mutableStateOf(false)
    private var lastDrag: Pair<Boolean, Offset>? = null

    val active: Boolean get() = entry != null

    fun placed(cell: BlockCell, where: LayoutCoordinates) {
        if (cell.block is TextBlock) shown[cell.key] = cell to where
    }

    fun gone(key: BlockKey) {
        shown.remove(key)
    }

    fun clear() {
        entry = null
        edge = 0
        dragging = false
    }

    /** A long press on the words of [cell]: the word under the finger is chosen. False where there are no words. */
    fun begin(cell: BlockCell, at: Offset): Boolean {
        val b = cell.block as? TextBlock ?: return false
        if (b.key.part < 0) return false
        val message = model.entryOf(b.key)?.takeIf { it.text != null } ?: return false
        val s = cell.drawn()?.selectable ?: return false
        val offset = offsetAt(s, at, strict = true) ?: return false
        val (from, to) = wordAt(s.words.layout.text, offset) ?: return false
        order = blocksOf(message).withIndex().associate { it.value.key.part to it.index }
        first = Spot(b.key.part, from)
        last = Spot(b.key.part, to)
        entry = message.key
        return true
    }

    /** The whole message. */
    fun all() {
        val message = message() ?: return
        val blocks = blocksOf(message)
        if (blocks.isEmpty()) return
        first = Spot(blocks.first().key.part, 0)
        last = Spot(blocks.last().key.part, lengthOf(blocks.last()))
    }

    /** What of [key] is chosen, or null. */
    fun rangeOf(key: BlockKey, length: Int): IntRange? {
        if (key.entry != entry) return null
        val i = order[key.part] ?: return null
        val a = order[first.part] ?: return null
        val z = order[last.part] ?: return null
        if (i < a || i > z) return null
        val from = if (i == a) first.at else 0
        val to = if (i == z) last.at else length
        return if (to > from) from until to else null
    }

    /** The highlight over what of the block is chosen. */
    fun paint(scope: DrawScope, key: BlockKey, drawn: Drawn) {
        val s = drawn.selectable ?: return
        val layout = s.words.layout
        val range = rangeOf(key, layout.text.length) ?: return
        path.reset()
        layout.getSelectionPath(range.first, range.last + 1, path)
        pen.color = drawn.look.theme.accent.base.copy(alpha = HIGHLIGHT).toArgb()
        val c = scope.drawContext.canvas.nativeCanvas
        c.translate(s.x, s.y)
        c.drawPath(path, pen)
        c.translate(-s.x, -s.y)
    }

    /** Where the start or the end is drawn; null while its block is off the screen. */
    fun end(start: Boolean): End? {
        val key = entry ?: return null
        val spot = if (start) first else last
        val layer = layer ?: return null
        val (cell, where) = shown[BlockKey(key, spot.part)] ?: return null
        if (!where.isAttached || !layer.isAttached) return null
        val s = cell.drawn()?.selectable ?: return null
        val layout = s.words.layout
        val at = spot.at.coerceIn(0, layout.text.length)
        var line = layout.getLineForOffset(at)
        // The end of a line is where the line ends, not the start of the next.
        val x = if (!start && line > 0 && at == layout.getLineStart(line)) layout.getLineRight(--line) else layout.getPrimaryHorizontal(at)
        val local = Offset(s.x + x, s.y + layout.getLineBottom(line))
        return End(layer.localPositionOf(where, local), (layout.getLineBottom(line) - layout.getLineTop(line)).toFloat())
    }

    /** Where what is chosen begins: its block, and the place in the text that block was made of. */
    fun start(): Pair<BlockKey, Int>? {
        val key = entry?.let { BlockKey(it, first.part) } ?: return null
        val block = message()?.blocks?.firstOrNull { it.key == key } as? TextBlock ?: return null
        return key to (model.renderer.drawn(block)?.selectable?.words?.sourceAt(first.at) ?: first.at)
    }

    /** The place in the text of [cell] under a finger; null beside its lines. */
    fun placeAt(cell: BlockCell, at: Offset): Int? {
        val s = cell.drawn()?.selectable ?: return null
        return offsetAt(s, at, strict = true)?.let(s.words::sourceAt)
    }

    /** Where the bar stands: around what is chosen of the screen, in the root. */
    fun box(): Rect? {
        val layer = layer ?: return null
        val a = end(true)
        val z = end(false)
        val width = layer.size.width.toFloat()
        val rect = when {
            a != null && z != null && abs(a.point.y - z.point.y) < 1f ->
                Rect(minOf(a.point.x, z.point.x), a.point.y - a.line, maxOf(a.point.x, z.point.x), z.point.y)
            a != null && z != null -> Rect(0f, a.point.y - a.line, width, z.point.y)
            a != null -> Rect(0f, a.point.y - a.line, width, layer.size.height.toFloat())
            z != null -> Rect(0f, 0f, width, z.point.y)
            else -> return null
        }
        val topLeft = layer.localToRoot(rect.topLeft)
        return Rect(topLeft, rect.size)
    }

    /** A handle was moved to [point] of the layer: the nearest place in the message's text, never past the other end. */
    fun drag(start: Boolean, point: Offset) {
        lastDrag = start to point
        val key = entry ?: return
        val layer = layer ?: return
        var best: Spot? = null
        var distance = Float.MAX_VALUE
        for ((k, pair) in shown) {
            if (k.entry != key || k.part !in order) continue
            val (cell, where) = pair
            if (!where.isAttached) continue
            val s = cell.drawn()?.selectable ?: continue
            val local = where.localPositionOf(layer, point)
            val top = s.y
            val bottom = s.y + s.words.layout.height
            val d = if (local.y < top) top - local.y else if (local.y > bottom) local.y - bottom else 0f
            if (d < distance) {
                distance = d
                best = Spot(k.part, offsetAt(s, local, strict = false) ?: continue)
            }
        }
        val spot = best ?: return
        if (start) {
            if (before(spot, last)) first = spot
        } else if (before(first, spot)) last = spot
    }

    /** The list moved under a held handle: it is where the finger is again. */
    fun again() {
        val (start, point) = lastDrag ?: return
        drag(start, point)
    }

    /** The chosen words as they read, or as Markdown. */
    fun text(markdown: Boolean): String {
        val message = message() ?: return ""
        val out = StringBuilder()
        var title = false
        for (b in blocksOf(message)) {
            val s = model.renderer.drawn(b)?.selectable
            val length = s?.words?.layout?.text?.length ?: b.text.text.length
            val range = rangeOf(b.key, length) ?: continue
            val from = range.first
            val to = range.last + 1
            val piece = when {
                s == null -> b.text.text.substring(from.coerceAtMost(b.text.text.length), to.coerceAtMost(b.text.text.length))
                markdown -> s.words.markdown(from, to)
                else -> s.words.plain(from, to)
            }
            // What follows the title of an alert is in its quote.
            if (out.isNotEmpty()) out.append(if (markdown && !title) "\n\n" else "\n")
            if (markdown) out.append(prefix(b, whole = from == 0))
            title = b.role == TextRole.Alert && from == 0 && to == length
            out.append(if (markdown && title) "[!${piece.uppercase()}]" else piece)
        }
        return out.toString()
    }

    fun message(): Entry? {
        val key = entry ?: return null
        return model.items.entries.firstOrNull { it.key == key }
    }

    private fun blocksOf(message: Entry): List<TextBlock> = message.blocks.filterIsInstance<TextBlock>().filter { it.key.part >= 0 }

    private fun lengthOf(b: TextBlock): Int = model.renderer.drawn(b)?.selectable?.words?.layout?.text?.length ?: b.text.text.length

    private fun before(a: Spot, b: Spot): Boolean {
        val i = order[a.part] ?: return false
        val j = order[b.part] ?: return false
        return i < j || (i == j && a.at < b.at)
    }

    /** What stands before a block in Markdown: its heading marks, quotes and, where it starts its item, the marker. */
    private fun prefix(b: TextBlock, whole: Boolean): String {
        val out = StringBuilder()
        for (level in 0 until b.nest.depth) {
            val kind = b.nest.kind(level)
            val opens = whole && b.nest.opens(level)
            out.append(
                when (kind) {
                    LevelKind.QUOTE -> "> "
                    LevelKind.BULLET -> if (opens) "- " else "  "
                    LevelKind.ORDERED -> if (opens) "${b.nest.number(level)}. " else "   "
                    LevelKind.TASK_OPEN -> if (opens) "- [ ] " else "  "
                    LevelKind.TASK_DONE -> if (opens) "- [x] " else "  "
                },
            )
        }
        if (b.role == TextRole.Heading && whole) out.append("#".repeat(b.level.coerceIn(1, 6))).append(' ')
        return out.toString()
    }

    private fun offsetAt(s: Selectable, at: Offset, strict: Boolean): Int? {
        val layout = s.words.layout
        if (layout.text.isEmpty()) return null
        val x = at.x - s.x
        val y = at.y - s.y
        if (strict && (y < 0 || y >= layout.height)) return null
        val line = layout.getLineForVertical(y.roundToInt().coerceIn(0, layout.height - 1))
        if (strict && (x < layout.getLineLeft(line) - SLOP || x > layout.getLineRight(line) + SLOP)) return null
        return layout.getOffsetForHorizontal(line, x)
    }

    private val path = Path()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)

    private companion object {
        /** T3: the focus colour at 0.32 behind the words. */
        const val HIGHLIGHT = 0.32f
        const val SLOP = 12f

        /** The word at [offset], or the one character there where it is no word. */
        fun wordAt(text: CharSequence, offset: Int): Pair<Int, Int>? {
            if (text.isEmpty()) return null
            val at = offset.coerceIn(0, text.length - 1)
            val words = BreakIterator.getWordInstance()
            words.setText(text.toString())
            val end = words.following(at).let { if (it == BreakIterator.DONE) text.length else it }
            val start = words.preceding(end).let { if (it == BreakIterator.DONE) 0 else it }
            if (start < end && (start until end).any { text[it].isLetterOrDigit() }) return start to end
            return at to at + 1
        }
    }
}

/** The handles and the bar of a selection, over the list. Nothing while nothing is chosen. */
@Composable
internal fun SelectionLayer(theme: Theme, model: ThreadModel, actions: ItemActions) {
    val selection = model.selection
    val key = selection.entry ?: return
    BackHandler { selection.clear() }
    val view = LocalView.current
    val bar = remember(selection) { SelectionBar(view, model, actions) }
    DisposableEffect(bar) { onDispose { bar.close() } }
    // The bar comes once the finger lifts and what is chosen has a place on the screen (never at the top of it for want of
    // one); it follows what is chosen, and keeps out of the way while the list, a handle or a finger moves.
    LaunchedEffect(key) {
        snapshotFlow {
            val moving = model.list.isScrollInProgress || selection.dragging || selection.touching
            Triple(moving, model.list.firstVisibleItemScrollOffset, if (moving) null else selection.box())
        }.collect { (moving, _, box) -> if (moving) bar.hide() else if (box != null) bar.moved() }
    }
    LaunchedEffect(key) {
        val step = 12.dp.value * view.resources.displayMetrics.density
        snapshotFlow { selection.edge }.collectLatest { e ->
            while (e != 0) {
                model.list.scrollBy(e * step)
                selection.again()
                delay(16)
            }
        }
    }
    Box(Modifier.fillMaxSize().onPlaced { selection.layer = it }) {
        Handle(theme, model, start = true)
        Handle(theme, model, start = false)
    }
}

/** A teardrop at one end, held and moved as the platform's. */
@Composable
private fun Handle(theme: Theme, model: ThreadModel, start: Boolean) {
    val selection = model.selection
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current.density
    val drawable = remember(context, start, theme, density) { handleOf(context, start, theme.accent.base.toArgb()) }
    val w = drawable.intrinsicWidth.takeIf { it > 0 } ?: (22 * density).roundToInt()
    val h = drawable.intrinsicHeight.takeIf { it > 0 } ?: (22 * density).roundToInt()
    // Where the handle points: the corner of its teardrop.
    val hot = if (start) w * 0.75f else w * 0.25f
    val magnifier = remember(view, density) { Magnifier.Builder(view).build() }
    var mine: LayoutCoordinates? = null
    var grab = Offset.Zero
    Box(
        Modifier
            .layout { m, _ ->
                val p = m.measure(Constraints.fixed(w, h))
                layout(w, h) {
                    // The list moves the words: so does the handle.
                    model.list.firstVisibleItemScrollOffset
                    model.list.firstVisibleItemIndex
                    selection.end(start)?.let { p.place((it.point.x - hot).roundToInt(), it.point.y.roundToInt()) }
                }
            }
            .onPlaced { mine = it }
            .pointerInput(start, drawable, magnifier) {
                val edgeZone = 48.dp.toPx()
                fun follow(finger: Offset) {
                    val layer = selection.layer ?: return
                    val handle = mine ?: return
                    val inLayer = layer.localPositionOf(handle, finger)
                    val line = selection.end(start)?.line ?: 0f
                    val point = layer.localPositionOf(handle, finger - grab + Offset(hot, 0f)) - Offset(0f, line / 2)
                    selection.drag(start, point)
                    selection.edge = when {
                        inLayer.y < edgeZone -> -1
                        inLayer.y > layer.size.height - edgeZone -> 1
                        else -> 0
                    }
                    selection.end(start)?.let { e ->
                        val root = layer.localToRoot(e.point - Offset(0f, e.line / 2))
                        magnifier.show(root.x, root.y)
                    }
                }
                detectDragGestures(
                    onDragStart = { down ->
                        grab = down
                        selection.dragging = true
                    },
                    onDragEnd = {
                        selection.dragging = false
                        selection.edge = 0
                        magnifier.dismiss()
                    },
                    onDragCancel = {
                        selection.dragging = false
                        selection.edge = 0
                        magnifier.dismiss()
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        follow(change.position)
                    },
                )
            }
            .drawBehind {
                drawable.setBounds(0, 0, w, h)
                drawable.draw(drawContext.canvas.nativeCanvas)
            },
    )
}

/** The platform's own teardrops, in the focus colour as T3's. */
private fun handleOf(context: Context, start: Boolean, color: Int): Drawable {
    val a = context.obtainStyledAttributes(intArrayOf(if (start) android.R.attr.textSelectHandleLeft else android.R.attr.textSelectHandleRight))
    val d = try {
        a.getDrawable(0)
    } finally {
        a.recycle()
    }
    // Every platform theme has them; a round mark where one would not.
    val drawable = (d ?: ShapeDrawable(OvalShape()).apply {
        val size = (22 * context.resources.displayMetrics.density).roundToInt()
        intrinsicWidth = size
        intrinsicHeight = size
    }).mutate()
    drawable.setTint(color)
    return drawable
}

/** The platform's floating bar over a selection: Copy, Cite on a reply, Copy as Markdown, Share, Select all. */
private class SelectionBar(private val view: View, private val model: ThreadModel, private val actions: ItemActions) : ActionMode.Callback2() {
    private var mode: ActionMode? = null
    private var closing = false

    /** Where the bar last stood: kept while what is chosen has no place for a moment, so it never jumps to the top. */
    private var last: android.graphics.Rect? = null

    fun moved() {
        val m = mode
        if (m == null) {
            mode = view.startActionMode(this, ActionMode.TYPE_FLOATING)
            return
        }
        m.hide(0)
        m.invalidateContentRect()
    }

    fun hide() {
        mode?.hide(HIDDEN_MS)
    }

    fun close() {
        closing = true
        mode?.finish()
        mode = null
        closing = false
    }

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        val message = model.selection.message() ?: return false
        menu.add(Menu.NONE, COPY, 0, "Copy").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        if (actions.cites(message)) menu.add(Menu.NONE, CITE, 1, "Cite").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        if (actions.reads(message)) menu.add(Menu.NONE, READ, 1, "Read from here").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(Menu.NONE, MARKDOWN, 2, "Copy as Markdown")
        menu.add(Menu.NONE, SHARE, 3, "Share")
        menu.add(Menu.NONE, ALL, 4, "Select all")
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        val selection = model.selection
        val message = selection.message() ?: return false
        if (item.itemId == ALL) {
            selection.all()
            mode.invalidateContentRect()
            return true
        }
        val choice = when (item.itemId) {
            COPY -> Choice.Copy
            CITE -> Choice.Cite
            MARKDOWN -> Choice.Markdown
            SHARE -> Choice.Share
            READ -> Choice.Read
            else -> return false
        }
        if (choice == Choice.Read) {
            val start = selection.start()
            selection.clear()
            start?.let { actions.readFrom(message, it.first, it.second) }
            return true
        }
        val text = selection.text(markdown = choice == Choice.Markdown)
        val at = selection.box() ?: Rect.Zero
        selection.clear()
        actions.selected(message, choice, text, at)
        return true
    }

    override fun onDestroyActionMode(mode: ActionMode) {
        this.mode = null
        // Back, or the bar closed by the platform: the selection goes with it, as in a text view.
        if (!closing) model.selection.clear()
    }

    override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
        val box = model.selection.box()
        if (box != null) last = android.graphics.Rect(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
        last?.let(outRect::set) ?: outRect.set(0, 0, 0, 0)
    }

    private companion object {
        const val COPY = 1
        const val CITE = 2
        const val MARKDOWN = 3
        const val SHARE = 4
        const val ALL = 5
        const val READ = 6

        /** The longest the platform hides its bar for; asked again while the list moves. */
        const val HIDDEN_MS = 3000L
    }
}
