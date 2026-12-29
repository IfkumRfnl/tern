package dev.terncode.feature.thread.text

import dev.terncode.design.icons.Icons
import dev.terncode.feature.thread.model.Alert
import dev.terncode.feature.thread.model.CardPart
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.DetailsBlock
import dev.terncode.feature.thread.model.FoldBlock
import dev.terncode.feature.thread.model.Nest
import dev.terncode.feature.thread.model.NoteBlock
import dev.terncode.feature.thread.model.NoteMark
import dev.terncode.feature.thread.model.PictureBlock
import dev.terncode.feature.thread.model.RBlock
import dev.terncode.feature.thread.model.RText
import dev.terncode.feature.thread.model.RuleBlock
import dev.terncode.feature.thread.model.StepBlock
import dev.terncode.feature.thread.model.TableBlock
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.TextRole
import dev.terncode.feature.thread.model.WorkBlock
import dev.terncode.feature.thread.view.PictureSizes
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** Makes what is drawn of a block; null for blocks that are ordinary composables. Any thread, usually the text thread. */
internal class DrawnMaker(val look: Look, private val code: CodeMaker) {
    private val writer = Writer(look)
    private val lines = LineMaker(look, writer)
    private val tables = TableMaker(look, writer)

    fun make(block: RBlock): Drawn? = when (block) {
        is TextBlock -> text(block)
        is DetailsBlock -> text(block.head)
        is RuleBlock -> rule(block)
        is CodeBlock -> code(block, plain = false)
        is TableBlock -> table(block)
        is PictureBlock -> picture(block)
        is WorkBlock -> lines.work(block)
        is FoldBlock -> lines.fold(block)
        is StepBlock -> lines.step(block)
        is NoteBlock -> note(block)
        else -> null
    }

    /** Code without the colours it will have. */
    fun plain(block: CodeBlock): Drawn = code(block, plain = true)

    private fun text(b: TextBlock): Drawn {
        val place = place(b.nest, b.card)
        val alert = if (b.role == TextRole.Alert && b.nest.depth > 0) b.nest.alert(b.nest.depth - 1) else null
        val ink = when (b.role) {
            TextRole.Body -> look.body
            TextRole.Heading -> look.heading(b.level)
            TextRole.Html -> look.html
            TextRole.Alert -> alert?.let(look::alert) ?: look.body
            TextRole.Fold -> look.body
        }
        val shift = if (alert != null || b.role == TextRole.Fold) look.px(ICON_TEXT) else 0
        val words = writer.write(b.text, ink, place.width - shift)
        val plate = TextPlate(place.indent + place.width, words.height, look, listOf(TextPlate.Placed(words, (place.indent + shift).toFloat(), 0f)))
        // A card of one paragraph is as wide as its longest line.
        val used = if (b.card == CardPart.Only) ceil((0 until words.layout.lineCount).maxOfOrNull { words.layout.getLineMax(it) } ?: 0f).toInt() + place.indent + shift else 0
        val wide = minOf(look.bubble, used + 2 * look.cardX)
        val left = look.width - look.gutter - wide
        val room = if (used > 0) Room(look, b, words.height, left.toFloat(), wide.toFloat()) else Room(look, b, words.height)
        val x = (if (used > 0) left + look.cardX else place.left - place.indent).toFloat()
        val y = room.content.toFloat()
        val shape = alert?.let(::shapeOf) ?: if (b.role == TextRole.Fold) (if (b.level > 0) Icons.ChevronDown else Icons.ChevronRight) else null
        val icon = shape?.let { LineDrawn.Mark(it, alert?.let(look::colorOf) ?: look.theme.text.tertiary, x + place.indent, y + (ink.line - look.px(16f)) / 2f) }
        return TextDrawn(look, room.height, plate, x, y, room.card, icon).nested(b, x, y, y + words.height, ink)
    }

    /** With the bars and markers of what [b] stands in, whose content is from [top] to [bottom]; its first line is of [ink], [down] below the top. */
    private fun Drawn.nested(b: RBlock, x: Float, top: Float, bottom: Float, ink: Ink = look.body, down: Int = 0): Drawn {
        if (b.nest.depth > 0) inside(NestPlate(look, b.nest, height, Line(top, bottom, top + down + ink.baseline, ink.paint.textSize)), x)
        return this
    }

    private fun code(b: CodeBlock, plain: Boolean): Drawn {
        val place = place(b.nest, b.card)
        val drawn = code.make(look, b, place, plain)
        return drawn.nested(b, (place.left - place.indent).toFloat(), drawn.frame.top, drawn.frame.bottom, down = (look.px(CodeMaker.HEAD) - look.body.line) / 2)
    }

    private fun table(b: TableBlock): Drawn {
        val drawn = tables.make(b, NestPlate.widthOf(look, b.nest))
        return drawn.nested(b, look.gutter.toFloat(), look.px(b.top).toFloat(), drawn.height.toFloat(), down = look.px(6f))
    }

    private fun rule(b: RuleBlock): Drawn {
        val place = place(b.nest, b.card)
        val high = look.px(RULE)
        val room = Room(look, b, high)
        val top = room.content.toFloat()
        return FrameDrawn(look, room.height, room.card, top + high / 2f, place.left.toFloat(), place.width.toFloat()).nested(b, (place.left - place.indent).toFloat(), top, top + high)
    }

    /** Its place as T3 gives it ([PictureSizes]): fixed once laid out, so nothing moves when the picture comes. */
    private fun picture(b: PictureBlock): Drawn {
        val place = place(b.nest, b.card)
        val dp = look.density.density
        val (w, h) = PictureSizes.placeOf(b.target.href, place.width / dp)
        val width = (w * dp).roundToInt().coerceIn(1, max(1, place.width))
        val height = max(1, (h * dp).roundToInt())
        // T3 shows what the picture is called under it, whether it came or not.
        val words = if (b.alt.isBlank()) null else writer.write(RText.plain(b.alt.trim()), look.caption, max(1, place.width))
        val inner = height + (words?.let { look.px(CAPTION_GAP) + it.height } ?: 0)
        val room = Room(look, b, inner)
        val top = room.content.toFloat()
        val plate = TextPlate(place.width, words?.height ?: 0, look, listOfNotNull(words?.let { TextPlate.Placed(it, 0f, 0f) }))
        val box = PictureDrawn.PictureBox(place.left.toFloat(), top, width.toFloat(), height.toFloat())
        return PictureDrawn(look, room.height, plate, box, room.card, b.target).nested(b, (place.left - place.indent).toFloat(), top, top + inner)
    }

    private fun note(b: NoteBlock): Drawn {
        if (b.divides) return divider(b)
        val x = look.gutter + look.px(NOTE_TEXT)
        val wide = look.width - x - look.gutter
        val top = look.px(b.top + 2f)
        val parts = ArrayList<TextPlate.Placed>(2)
        var y = 0
        if (b.title.isNotEmpty()) {
            val title = writer.write(RText.plain(b.title), if (b.bad) look.labelBad else look.label, wide)
            parts += TextPlate.Placed(title, 0f, 0f)
            y = title.height + look.px(TITLE_GAP)
        }
        if (b.text.text.isNotEmpty() || parts.isEmpty()) {
            val ink = if (b.title.isNotEmpty()) look.detail else if (b.bad) look.labelBad else look.label
            val words = writer.write(b.text, ink, wide)
            parts += TextPlate.Placed(words, 0f, y.toFloat())
            y += words.height
        }
        val color = if (b.bad) look.theme.status.dangerText else look.theme.text.tertiary
        val mark = LineDrawn.Mark(shapeOf(b.mark), color, (look.gutter + look.px(2f)).toFloat(), (top + look.px(1f)).toFloat())
        return LineDrawn(look, top + y + look.px(2f), TextPlate(look.width - x, y, look, parts), mark, x = x.toFloat(), y = top.toFloat())
    }

    private fun divider(b: NoteBlock): Drawn {
        val before = look.px(DIVIDER_TEXT)
        val words = writer.write(b.text, if (b.bad) look.captionBad else look.caption, look.room - 2 * look.px(DIVIDER_LINE) - before)
        val used = ceil((0 until words.layout.lineCount).maxOfOrNull { words.layout.getLineMax(it) } ?: 0f)
        val wide = before + used
        val top = look.px(b.top + DIVIDER_PAD)
        val color = if (b.bad) look.theme.status.dangerText else look.theme.text.tertiary
        val icon = LineDrawn.Mark(shapeOf(b.mark), color, look.gutter + (look.room - wide) / 2, 0f)
        val plate = TextPlate(ceil(used).toInt(), words.height, look, listOf(TextPlate.Placed(words, 0f, 0f)))
        return DividerDrawn(look, top + words.height + look.px(DIVIDER_PAD), plate, icon, top.toFloat(), wide)
    }

    private fun place(nest: Nest, card: CardPart): Place {
        val inset = if (card == CardPart.None) 0 else look.cardX
        val indent = NestPlate.widthOf(look, nest)
        val left = (if (card == CardPart.None) look.gutter else look.bubbleLeft) + inset + indent
        return Place(left, look.width - look.gutter - inset - left, indent)
    }

    companion object {
        private const val NOTE_TEXT = 28f

        /** The icon of an alert or the arrow of a fold, and the gap after it. */
        private const val ICON_TEXT = 23f
        private const val RULE = 9f
        private const val TITLE_GAP = 2f

        /** T3 ThreadMarkdownImage: `gap: 6`. */
        const val CAPTION_GAP = 6f

        /** The icon of a divider and the gap after it; the least of its line at each side with the gap to the words. */
        const val DIVIDER_TEXT = 20f
        private const val DIVIDER_LINE = 28f
        private const val DIVIDER_PAD = 4f

        fun shapeOf(alert: Alert) = when (alert) {
            Alert.Note -> Icons.Info
            Alert.Tip -> Icons.Bulb
            Alert.Important -> Icons.Notice
            Alert.Warning -> Icons.Warning
            Alert.Caution -> Icons.Caution
        }

        fun shapeOf(mark: NoteMark) = when (mark) {
            NoteMark.Check -> Icons.Check
            NoteMark.No -> Icons.Close
            NoteMark.Stop -> Icons.Stop
            NoteMark.Info -> Icons.Info
            NoteMark.Warning -> Icons.Warning
            NoteMark.Compact -> Icons.Layers
            NoteMark.Handoff -> Icons.Steer
            NoteMark.Fork -> Icons.Fork
            NoteMark.Thread -> Icons.Thought
            NoteMark.Lock -> Icons.Key
            NoteMark.Link -> Icons.Link
            NoteMark.Mail -> Icons.Mail
            NoteMark.Bell -> Icons.Bell
            NoteMark.Plan -> Icons.Plan
            NoteMark.Question -> Icons.Question
            NoteMark.Session -> Icons.Refresh
            NoteMark.Switch -> Icons.Bolt
        }
    }
}

/** Where the words of a block stand across the screen. [indent] is the part of it that quotes and lists take. */
internal class Place(val left: Int, val width: Int, val indent: Int)

/** The room of a block from top to bottom, with the part of a card it draws. */
internal class Room(look: Look, b: RBlock, inner: Int, left: Float = Float.NaN, wide: Float = Float.NaN) {
    private val above = look.px(b.top)

    /** Where the content begins. */
    val content = when {
        b.card == CardPart.None -> above
        b.card.first -> above + look.cardY
        else -> above
    }
    val height = content + inner + if (b.card.last) look.cardY else 0

    /** The room above a block inside the card belongs to the card. */
    val card: CardFrame? = if (b.card == CardPart.None) null else CardFrame(b.card, if (b.card.first) above.toFloat() else 0f, height.toFloat(), left, wide)
}
