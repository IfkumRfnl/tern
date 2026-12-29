package dev.terncode.feature.thread.text

import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.text.ColumnWidths
import dev.terncode.feature.thread.model.FoldBlock
import dev.terncode.feature.thread.model.StepBlock
import dev.terncode.feature.thread.model.StepEnd
import dev.terncode.feature.thread.model.StepKind
import dev.terncode.feature.thread.model.TableBlock
import dev.terncode.feature.thread.model.RText
import dev.terncode.feature.thread.model.WorkBlock
import dev.terncode.feature.thread.model.workedWords
import dev.terncode.markdown.Align
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Work lines and their steps. */
internal class LineMaker(private val look: Look, private val writer: Writer) {
    private val touch = look.px(48f)
    private val gutter = look.gutter

    /** What a group did; its words begin where the text of a reply does, with a small arrow behind them. */
    fun work(b: WorkBlock): Drawn {
        // Its words are alive: [dev.terncode.feature.thread.ui.LiveLine].
        if (b.work.running != null) return LineDrawn(look, look.px(b.top) + touch, LinePlate(look.width, look.px(b.top) + touch, emptyList()), null)
        val (said, quiet) = workedWords(b.work)
        val icon = b.work.icon?.let { LineDrawn.Mark(Icons.Box, look.theme.text.tertiary, gutter.toFloat(), look.px(b.top) + touch / 2f - look.px(8f)) }
        return opening(said, quiet, look.px(b.top), gutter + if (icon != null) look.px(ICON) else 0, look.width - gutter, b.open, icon)
    }

    /** The fold of a settled run: `Worked for 46s`, and quieter what it did. While agents stand for the work of a run that goes on, it shows that work. */
    fun fold(b: FoldBlock): Drawn {
        val end = look.width - gutter - if (b.agents != null) look.px(AGENTS) else 0
        val files = if (b.work.files == 0) "" else " · ${b.work.files} file${if (b.work.files == 1) "" else "s"}"
        val quiet = if (b.work.steps == 0) "" else " · ${b.work.steps} step${if (b.work.steps == 1) "" else "s"}$files"
        return opening(b.words, quiet, look.px(b.top), gutter, end, b.open, null)
    }

    private fun opening(said: String, quiet: String, top: Int, x: Int, end: Int, open: Boolean, icon: LineDrawn.Mark?): Drawn {
        val height = top + touch
        val text = SpannableStringBuilder(said).append(quiet)
        text.setSpan(Spans.Coloured(look.theme.text.tertiary).span(), said.length, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val room = look.px(ARROW_GAP + ARROW)
        val line = writer.line(text, look.label, end - room - x)
        val arrow = LineDrawn.Mark(
            if (open) Icons.ChevronDown else Icons.ChevronRight, look.theme.text.tertiary,
            x + line.getLineMax(0) + look.px(ARROW_GAP), top + (touch - look.px(ARROW)) / 2f,
        )
        return LineDrawn(look, height, LinePlate(look.width, height, listOf(middle(line, x, top))), icon, arrow = arrow)
    }

    fun step(b: StepBlock): Drawn {
        val top = if (b.card.first) look.px(GROUP_TOP) else 0
        val ends = b.card.last && !b.open
        val height = top + touch + if (ends) look.px(GROUP_END) else 0
        val parts = ArrayList<LinePlate.Placed>(3)
        val x = gutter + look.px(STEP)
        val right = end(b.step.end, b.step.live, top, parts)
        val ink = when {
            b.step.mono -> if (b.open) look.stepCodeOpen else look.stepCode
            else -> if (b.open) look.stepOpen else look.step
        }
        val path = b.step.kind == StepKind.Read || b.step.kind == StepKind.Edit
        parts += middle(writer.line(b.step.label, ink, right - look.px(10f) - x, head = path), x, top)
        val center = top + touch / 2f
        val rail = LineDrawn.Rail(gutter + look.px(1f) * RAIL, if (b.card.first) center else 0f, if (ends) center else height.toFloat())
        val mark = LineDrawn.Mark(
            shapeOf(b.step.kind), if (b.open) look.theme.text.primary else look.theme.text.tertiary,
            (gutter + look.px(2f)).toFloat(), center - look.px(8f), hides = true,
        )
        return LineDrawn(look, height, LinePlate(look.width, height, parts), mark, rail)
    }

    /** Returns where the label has to end. */
    private fun end(end: StepEnd, live: Boolean, top: Int, parts: MutableList<LinePlate.Placed>): Int {
        var right = look.width - gutter
        if (live) return right - look.px(LIVE)
        if (end.isDiff) {
            if (end.removed > 0) right = put("−${end.removed}", look.removed, right, top, parts) - look.px(5f)
            if (end.added > 0 || end.removed == 0) right = put("+${end.added}", look.added, right, top, parts)
            return right
        }
        if (end.text.isEmpty()) return right
        return put(end.text, if (end.bad) look.stepBad else look.stepEnd, right, top, parts)
    }

    private fun put(text: String, ink: Ink, right: Int, top: Int, parts: MutableList<LinePlate.Placed>): Int {
        val line = writer.line(text, ink, look.room / 2)
        val x = right - ceil(line.getLineMax(0)).toInt()
        parts += middle(line, x, top)
        return x
    }

    private fun middle(line: Layout, x: Int, top: Int) = LinePlate.Placed(line, x.toFloat(), top + (touch - line.height) / 2f)

    companion object {
        /** The arrow of a line that opens, and what is between it and the words. */
        const val ARROW = 12f
        const val ARROW_GAP = 5f

        /** The icon of a group's tools and the gap after it. */
        private const val ICON = 22f

        /** The room of "12 active agents" at the end of a fold. */
        private const val AGENTS = 132f
        private const val STEP = 30f
        private const val RAIL = 9.5f
        private const val LIVE = 20f

        /** `.ws{padding:2px 0 4px}`, and the margin that an open line has back. */
        const val GROUP_TOP = 2f
        const val GROUP_END = 10f

        fun shapeOf(kind: StepKind): IconShape = when (kind) {
            StepKind.Run -> Icons.Terminal
            StepKind.Read -> Icons.File
            StepKind.Edit -> Icons.Pencil
            StepKind.Search -> Icons.Search
            StepKind.Think -> Icons.Thought
            StepKind.Web -> Icons.Globe
            StepKind.Tool -> Icons.Box
            StepKind.Agent -> Icons.Agents
            StepKind.Plan -> Icons.Plan
            StepKind.Notice -> Icons.Bell
        }
    }
}

/**
 * Tables: a card whose head is in bold on a ground of its own, a line between rows. As wide as the screen where that can be read
 * ([ColumnWidths]) and no wider than it needs; one that is wider moves under the edges of its card.
 */
internal class TableMaker(private val look: Look, private val writer: Writer) {
    private val padX = look.px(12f)
    private val padY = look.px(9f)
    private val widest = look.px(WIDEST)

    fun make(b: TableBlock, indent: Int): Drawn {
        val widths = widths(b, indent)
        val parts = ArrayList<TextPlate.Placed>()
        val lines = ArrayList<Int>()
        var y = 0
        if (b.ends.first) y = row(b, b.head, look.cellHead, widths, y, parts, lines)
        val head = y
        for (row in b.rows) y = row(b, row, look.cell, widths, y, parts, lines)
        if (b.ends.last && lines.isNotEmpty()) lines.removeAt(lines.size - 1)
        val top = look.px(b.top)
        val total = widths.sum()
        val frame = TableDrawn.Frame((look.gutter + indent).toFloat(), top.toFloat(), min(total, look.room - indent).toFloat(), b.ends, head.toFloat(), lines.toIntArray())
        return TableDrawn(look, top + y, TextPlate(total, y, look, parts), frame)
    }

    /** Each with the room at both sides of its words. */
    private fun widths(b: TableBlock, indent: Int): IntArray {
        val columns = b.head.size
        val natural = IntArray(columns) { c -> min(ceil(max(look.cellHead.width(b.head[c].text), b.sample.maxOfOrNull { widthOf(it[c]) } ?: 0f)).toInt() + 1, widest) }
        val least = IntArray(columns) { c ->
            val word = max(look.cellHead.width(longest(b.head[c])), b.sample.maxOfOrNull { wordOf(it[c]) } ?: 0f)
            ColumnWidths.least(natural[c], ceil(word).toInt() + 1, look.px(ColumnWidths.SOME), look.px(ColumnWidths.MOST))
        }
        val widths = ColumnWidths.of(least, natural, look.room - indent - 2 * padX * columns, look.px(ColumnWidths.WIDE))
        return IntArray(columns) { c -> widths[c] + 2 * padX }
    }

    private fun isPlain(text: RText) = (0 until text.runCount).all { text.style(it) == 0 } && text.text.indexOf('\n') < 0

    /** Its longest word, by its characters: one is measured, not all. Code and bold are wider. */
    private fun wordOf(text: RText): Float = look.cell.width(longest(text)) * if (isPlain(text)) 1f else STYLED

    private fun longest(text: RText): String = text.text.splitToSequence(' ', '\n').maxByOrNull { it.length }.orEmpty()

    /** Styled cells are shaped: code and bold are wider. */
    private fun widthOf(text: RText): Float {
        if (isPlain(text)) return look.cell.width(text.text)
        val layout = writer.write(text, look.cell, widest).layout
        return (0 until layout.lineCount).maxOfOrNull { layout.getLineMax(it) } ?: 0f
    }

    private fun row(b: TableBlock, cells: List<RText>, ink: Ink, widths: IntArray, top: Int, parts: MutableList<TextPlate.Placed>, lines: MutableList<Int>): Int {
        var x = 0
        var height = ink.line
        for (c in cells.indices) {
            val room = widths[c] - 2 * padX
            val words = writer.write(cells[c], ink, room)
            val used = (0 until words.layout.lineCount).maxOfOrNull { words.layout.getLineMax(it) } ?: 0f
            val shift = when (b.aligns[c]) {
                Align.RIGHT -> room - used
                Align.CENTER -> (room - used) / 2
                else -> 0f
            }
            parts += TextPlate.Placed(words, x + padX + max(0f, shift), (top + padY).toFloat())
            height = max(height, words.height)
            x += widths[c]
        }
        val bottom = top + height + 2 * padY + max(1, look.px(1f))
        lines += bottom
        return bottom
    }

    private companion object {
        /** Longer cells ask for no more. */
        const val WIDEST = 900f
        const val STYLED = 1.15f
    }
}
