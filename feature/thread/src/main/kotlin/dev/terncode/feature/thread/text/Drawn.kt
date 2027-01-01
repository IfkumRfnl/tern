package dev.terncode.feature.thread.text

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.drawSurface
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.drawIcon
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.hairline
import dev.terncode.design.tokens.tableHead
import dev.terncode.design.tokens.tableLine
import dev.terncode.design.tokens.tableRows
import dev.terncode.design.tokens.well
import dev.terncode.feature.thread.model.CardPart
import dev.terncode.markdown.Target

/**
 * A block as it is drawn with one [Look]: how high its item is, its recorded parts, and how they are put together.
 * Made off the main thread; nothing in it changes but the recordings and, for code, the [plates] with their colours.
 */
internal abstract class Drawn(val look: Look, val height: Int) {
    protected abstract val plates: List<Recorded>

    /** The bars and markers of the quotes and lists around it. */
    private var nest: NestPlate? = null
    private var nestX = 0f

    fun inside(plate: NestPlate, x: Float) {
        nest = plate
        nestX = x
    }

    /** How far it can be moved sideways. */
    open val reach: Float get() = 0f

    fun record() {
        for (p in plates) p.record()
        nest?.record()
    }

    fun forget() {
        for (p in plates) p.forget()
        nest?.forget()
    }

    /** How much of the card behind it there is: less than all only while a message is on its way to its place. */
    protected var ground = 1f
        private set

    /** As [draw], with so much of its card. */
    fun drawOn(scope: DrawScope, ground: Float) {
        this.ground = ground
        draw(scope, 0f)
        this.ground = 1f
    }

    /** Main thread. False when something had to be drawn here that should have been recorded. */
    fun draw(scope: DrawScope, x: Float): Boolean {
        val replayed = paint(scope, x)
        return nest?.let { scope.replay(it, nestX, 0f) && replayed } ?: replayed
    }

    protected abstract fun paint(scope: DrawScope, x: Float): Boolean

    /** What a tap at this point opens. */
    open fun targetAt(x: Float, y: Float): Target? = null

    /** The text of it that can be selected, and where it stands in the item. */
    open val selectable: Selectable? get() = null

    protected fun DrawScope.replay(plate: Recorded, x: Float, y: Float): Boolean = plate.draw(drawContext.canvas.nativeCanvas, x, y)
}

/** Prose: paragraphs, headings, the user's words. */
internal class TextDrawn(
    look: Look, height: Int, private val plate: TextPlate, private val x: Float, private val y: Float, private val card: CardFrame?,
    /** Before the title of an alert and the summary of a fold. */
    private val icon: LineDrawn.Mark? = null,
) : Drawn(look, height) {
    override val plates get() = listOf(plate)

    override fun paint(scope: DrawScope, x: Float): Boolean {
        card?.draw(scope, look, ground)
        icon?.let { with(scope) { drawIcon(it.shape, it.color, Offset(it.x, it.y), 16.dp) } }
        return scope.replay(plate, this.x, y)
    }

    override fun targetAt(x: Float, y: Float) = plate.targetAt(x - this.x, y - this.y)

    override val selectable = Selectable(plate.main.words, x + plate.main.x, y + plate.main.y, card != null)
}

/** Text that can be selected: [words], whose top left is at [x], [y] in the item; [onCard]: over a card's own ground. */
internal class Selectable(val words: Words, val x: Float, val y: Float, val onCard: Boolean)

/** Nothing but its place: a rule, or the inside of a card that something else fills. */
internal class FrameDrawn(look: Look, height: Int, private val card: CardFrame?, private val rule: Float, private val from: Float, private val wide: Float) : Drawn(look, height) {
    override val plates get() = emptyList<Recorded>()

    override fun paint(scope: DrawScope, x: Float): Boolean {
        card?.draw(scope, look, ground)
        if (rule >= 0f) {
            val h = scope.hairline()
            scope.drawRect(look.theme.stroke.subtle, Offset(from, rule), Size(wide, h))
        }
        return true
    }
}

/** The part of a raised card that an item draws; its sides meet those of its neighbours. */
internal class CardFrame(
    private val part: CardPart, private val top: Float, private val bottom: Float,
    private val from: Float = Float.NaN, private val wide: Float = Float.NaN,
) {
    fun draw(scope: DrawScope, look: Look, alpha: Float = 1f) = with(scope) {
        if (alpha <= 0f) return@with
        val fill = look.theme.bg.mine.let { if (alpha < 1f) it.copy(alpha = it.alpha * alpha) else it }
        val edge = look.theme.edge.let { if (alpha < 1f) it.copy(alpha = it.alpha * alpha) else it }
        val left = if (from.isNaN()) look.bubbleLeft.toFloat() else from
        val area = Size(if (wide.isNaN()) look.bubble.toFloat() else wide, bottom - top)
        if (part == CardPart.Only) {
            drawSurface(fill, edge, Radius.card.toPx(), Offset(left, top), area)
            return@with
        }
        // Longer than the item at the ends that are not the card's: cut off there.
        val over = Radius.card.toPx() * 2
        val from = if (part.first) top else top - over
        val to = if (part.last) bottom else bottom + over
        clipRect(left, top, left + area.width, bottom) {
            drawSurface(fill, edge, Radius.card.toPx(), Offset(left, from), Size(area.width, to - from))
        }
    }
}

/** A label with an icon: work lines, steps, notes. [rail] is the line that joins the steps of a group. */
internal class LineDrawn(
    look: Look,
    height: Int,
    private val plate: Recorded,
    private val icon: Mark?,
    private val rail: Rail? = null,
    private val x: Float = 0f,
    private val y: Float = 0f,
    /** The arrow behind the words of a line that opens. */
    private val arrow: Mark? = null,
) : Drawn(look, height) {
    class Mark(val shape: IconShape, val color: Color, val x: Float, val y: Float, val hides: Boolean = false)

    class Rail(val x: Float, val from: Float, val to: Float)

    override val plates get() = listOf(plate)

    override fun paint(scope: DrawScope, x: Float): Boolean = with(scope) {
        rail?.let { drawRect(look.theme.stroke.subtle, Offset(it.x, it.from), Size(hairline(), it.to - it.from)) }
        icon?.let {
            if (it.hides) drawRect(look.theme.bg.base, Offset(it.x - 2.dp.toPx(), it.y - 2.dp.toPx()), Size(20.dp.toPx(), 20.dp.toPx()))
            drawIcon(it.shape, it.color, Offset(it.x, it.y), 16.dp)
        }
        arrow?.let { drawIcon(it.shape, it.color, Offset(it.x, it.y), LineMaker.ARROW.dp) }
        replay(plate, this@LineDrawn.x, y)
    }
}

/** Where the parts of a code block are, in pixels of its item. */
internal class CodeFrame(val left: Float, val top: Float, val right: Float, val bodyTop: Float, val bodyBottom: Float, val bottom: Float, val bodyX: Float, val bodyY: Float)

/** `.cb`: head, code that moves sideways, and what leads to the rest of it. */
internal class CodeDrawn(
    look: Look,
    height: Int,
    val frame: CodeFrame,
    parts: Parts,
    private val card: CardFrame?,
    /** Of a diff that names its file. */
    private val hasFile: Boolean,
    private val ends: Ends,
) : Drawn(look, height) {
    class Parts(val head: Recorded, val body: Recorded, val more: Recorded?)

    private val head = parts.head
    private val body = parts.body
    private val more = parts.more
    override val plates get() = if (more == null) listOf(head, body) else listOf(head, body, more)
    /** [end] is the room behind the longest line, [moreIcon] where the button's icon stands. */
    class Ends(val end: Float, val moreIcon: Float)

    override val reach = maxOf(0f, body.width + (frame.bodyX - frame.left) + ends.end - (frame.right - frame.left))
    val isClipped: Boolean get() = more != null

    override fun paint(scope: DrawScope, x: Float): Boolean = with(scope) {
        card?.draw(this, look, ground)
        val area = Size(frame.right - frame.left, frame.bottom - frame.top)
        // On the page the fill alone, as T3's code; in a bubble it is the darker well it was.
        drawSurface(if (card == null) look.theme.well else look.theme.bg.inset, look.theme.edge, Radius.input.toPx(), Offset(frame.left, frame.top), area)
        val h = hairline()
        line(frame.bodyTop - h, h)
        var replayed = replay(head, frame.left, frame.top)
        if (hasFile) drawIcon(Icons.File, look.theme.text.tertiary, Offset(frame.left + 13.dp.toPx(), (frame.top + frame.bodyTop - 16.dp.toPx()) / 2), 16.dp)
        clipRect(frame.left + h, frame.bodyTop, frame.right - h, frame.bodyBottom) {
            replayed = replay(body, frame.bodyX - x, frame.bodyY) && replayed
        }
        if (more != null) {
            line(frame.bodyBottom, h)
            replayed = replay(more, frame.left, frame.bodyBottom + h) && replayed
            val side = 16.dp
            drawIcon(Icons.Expand, look.theme.text.secondary, Offset(frame.left + ends.moreIcon, frame.bodyBottom + h + (more.height - side.toPx()) / 2), side)
        }
        replayed
    }

    private fun DrawScope.line(y: Float, h: Float) = drawRect(look.theme.stroke.subtle, Offset(frame.left, y), Size(frame.right - frame.left, h))
}

/** A table, or a piece of a long one: it moves under the edges of its card, and what goes on past them fades. */
internal class TableDrawn(look: Look, height: Int, private val plate: TextPlate, private val frame: Frame) : Drawn(look, height) {
    /** [head]: how high the head is, 0 in a piece without one. [lines]: under which rows a line is, from [y]. */
    class Frame(val x: Float, val y: Float, val wide: Float, val part: CardPart, val head: Float, val lines: IntArray)

    override val plates get() = listOf(plate)
    override val reach = maxOf(0f, plate.width - frame.wide)
    private val headFades = fades(look.theme.tableHead)
    private val rowFades = fades(look.theme.tableRows)

    /** At the left and at the right edge, into the [ground] there. */
    private fun fades(ground: Color): Pair<Brush, Brush>? {
        if (reach <= 0f) return null
        val wide = look.px(FADE).toFloat()
        val end = frame.x + frame.wide
        val none = ground.copy(alpha = 0f)
        return Brush.horizontalGradient(listOf(ground, none), frame.x, frame.x + wide) to Brush.horizontalGradient(listOf(none, ground), end - wide, end)
    }

    override fun paint(scope: DrawScope, x: Float): Boolean = with(scope) {
        val bottom = frame.y + plate.height
        val right = frame.x + frame.wide
        val r = Radius.input.toPx()
        // Longer than the piece at the ends that are not the table's: cut off there.
        val from = if (frame.part.first) frame.y else frame.y - 2 * r
        val to = if (frame.part.last) bottom else bottom + 2 * r
        val h = hairline()
        var replayed = true
        clipRect(frame.x, frame.y, right, bottom) {
            val area = Size(frame.wide, to - from)
            drawSurface(look.theme.tableRows, look.theme.edge, r, Offset(frame.x, from), area)
            if (frame.head > 0f) clipRect(bottom = frame.y + frame.head) { drawSurface(look.theme.tableHead, look.theme.edge, r, Offset(frame.x, from), area) }
            for (line in frame.lines) drawRect(look.theme.tableLine, Offset(frame.x, frame.y + line - h), Size(frame.wide, h))
            clipRect(frame.x + h, frame.y, right - h, bottom) {
                replayed = replay(plate, frame.x - x, frame.y)
                val rows = frame.y + frame.head
                headFades?.let { fade(it, frame.y + r, rows - h, x) }
                rowFades?.let { fade(it, rows, bottom - r, x) }
            }
        }
        replayed
    }

    private fun DrawScope.fade(at: Pair<Brush, Brush>, from: Float, to: Float, x: Float) {
        if (to <= from) return
        val area = Size(look.px(FADE).toFloat(), to - from)
        if (x > 0f) drawRect(at.first, Offset(frame.x, from), area)
        if (x < reach) drawRect(at.second, Offset(frame.x + frame.wide - area.width, from), area)
    }

    override fun targetAt(x: Float, y: Float) = plate.targetAt(x - frame.x, y - frame.y)

    private companion object {
        const val FADE = 28f
    }
}

/** Across the thread, its words and their icon in the middle of a hairline: something about the context changed. */
internal class DividerDrawn(look: Look, height: Int, private val plate: TextPlate, private val icon: LineDrawn.Mark, private val y: Float, private val wide: Float) : Drawn(look, height) {
    override val plates get() = listOf(plate)

    override fun paint(scope: DrawScope, x: Float): Boolean = with(scope) {
        val gap = 12.dp.toPx()
        val mark = 14.dp
        val end = icon.x + wide
        val middle = y + plate.height / 2f
        val h = hairline()
        val gutter = look.gutter.toFloat()
        drawRect(look.theme.stroke.subtle, Offset(gutter, middle), Size(icon.x - gap - gutter, h))
        drawRect(look.theme.stroke.subtle, Offset(end + gap, middle), Size(look.width - gutter - end - gap, h))
        drawIcon(icon.shape, icon.color, Offset(icon.x, middle - mark.toPx() / 2), mark)
        replay(plate, icon.x + DrawnMaker.DIVIDER_TEXT.dp.toPx(), y)
    }
}

/** A picture that is not there yet: its place and its shape; its words are under it. */
internal class PictureDrawn(look: Look, height: Int, private val plate: Recorded, val box: PictureBox, private val card: CardFrame?, private val target: Target? = null) : Drawn(look, height) {
    class PictureBox(val left: Float, val top: Float, val width: Float, val height: Float)

    override val plates get() = listOf(plate)

    /** A picture that is not loaded opens what it names: a page in the browser, a file of the workspace. */
    override fun targetAt(x: Float, y: Float): Target? = target?.takeIf { x >= box.left && x <= box.left + box.width && y >= box.top && y <= box.top + box.height }

    override fun paint(scope: DrawScope, x: Float): Boolean = with(scope) {
        card?.draw(this, look, ground)
        val r = Radius.input.toPx()
        drawRoundRect(look.theme.bg.inset, Offset(box.left, box.top), Size(box.width, box.height), CornerRadius(r))
        val mark = 24.dp
        drawIcon(
            Icons.Image, look.theme.text.tertiary,
            Offset(box.left + (box.width - mark.toPx()) / 2, box.top + (box.height - mark.toPx()) / 2), mark,
        )
        replay(plate, box.left, box.top + box.height + DrawnMaker.CAPTION_GAP.dp.toPx())
    }
}
