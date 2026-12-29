package dev.terncode.feature.thread.text

import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.terncode.feature.thread.model.CodeWrap
import dev.terncode.feature.thread.model.DiffKind
import dev.terncode.feature.thread.model.DiffLine
import dev.terncode.markdown.highlight.Highlight
import kotlin.math.ceil
import kotlin.math.max

/** A piece of code, ready for drawing: text without tabs, its colours when they are known, and where lines are wrapped. */
/** [chat]: in the colours of a message ([dev.terncode.markdown.highlight.Inks.chat]) and not those of a file. */
internal class CodePiece(val text: String, val colours: Highlight?, val columns: Int, val chat: Boolean = false) {
    val isWrapped: Boolean get() = columns > 0
}

/** Makes plates of code. The choice between the two ways is made by the text alone. */
internal object CodePlates {
    fun of(look: Look, piece: CodePiece, minWidth: Int, ink: Ink = look.codeText): Recorded =
        if (CodeWrap.isCells(piece.text)) CellPlate.of(look, piece, minWidth, ink) else shaped(look, piece, minWidth, ink)

    /** Characters that do not fill one cell each: the system shapes and places them. */
    private fun shaped(look: Look, piece: CodePiece, minWidth: Int, ink: Ink): Recorded {
        val width = if (piece.isWrapped) ceil(piece.columns * ink.advance).toInt() else ceil(widest(piece.text, ink)).toInt() + 1
        val text = SpannableString(piece.text)
        val pens = look.pens.get()!!
        val colours = piece.colours
        if (colours != null) for (line in 0 until colours.lineCount) for (run in colours.firstRun(line) until colours.firstRun(line + 1)) {
            val color = pens.of(piece)[colours.kind(run)].color
            text.setSpan(ForegroundColorSpan(color), colours.start(line, run), colours.end(run), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return plate(look, Writer(look).coloured(text, ink, width), minWidth)
    }

    private fun plate(look: Look, words: Words, minWidth: Int) =
        TextPlate(max(words.layout.width, minWidth), words.height, look, listOf(TextPlate.Placed(words, 0f, 0f)))

    private fun widest(text: String, ink: Ink): Float = text.split('\n').maxOf { ink.width(it) }
}

/**
 * Code in cells of one width, without any `Layout`: one `drawTextRun` per coloured run, x from the column. Never
 * `PrecomputedText` (docs/decisions/005).
 */
internal class CellPlate private constructor(private val look: Look, private val piece: CodePiece, private val rows: IntArray, private val ink: Ink, width: Int) :
    Recorded(width, rows.size * ink.line) {

    override fun paint(c: Canvas) {
        val pens = look.pens.get()!!
        var line = 0
        var lineEnd = end(0)
        for (row in rows.indices) {
            val from = rows[row]
            while (from > lineEnd) {
                line++
                lineEnd = end(lineEnd + 1)
            }
            val to = if (row + 1 < rows.size) minOf(rows[row + 1], lineEnd) else lineEnd
            if (to > from) runs(c, pens, line, from, to, (row * ink.line + ink.baseline).toFloat())
        }
    }

    private fun end(from: Int) = piece.text.indexOf('\n', from).let { if (it < 0) piece.text.length else it }

    private fun runs(c: Canvas, pens: Pens, line: Int, from: Int, to: Int, y: Float) {
        val colours = piece.colours
        if (colours == null || line >= colours.lineCount) return run(c, pens, pens.of(piece)[0], from, from, to, y)
        val inks = pens.of(piece)
        var run = colours.firstRun(line)
        var at = from
        while (at < to) {
            while (colours.end(run) <= at) run++
            val end = minOf(colours.end(run), to)
            run(c, pens, inks[colours.kind(run)], from, at, end, y)
            at = end
        }
    }

    /** Space has no ink: it is neither shaped nor drawn. */
    private fun run(c: Canvas, pens: Pens, pen: Paint, lineFrom: Int, from: Int, to: Int, y: Float) {
        var a = from
        var b = to
        while (a < b && piece.text[a] == ' ') a++
        while (b > a && piece.text[b - 1] == ' ') b--
        if (a == b) return
        val chars = pens.chars(b - a)
        piece.text.toCharArray(chars, 0, a, b)
        c.drawTextRun(chars, 0, b - a, 0, b - a, (a - lineFrom) * ink.advance, y, false, pen)
    }

    companion object {
        fun of(look: Look, piece: CodePiece, minWidth: Int, ink: Ink): CellPlate {
            val text = piece.text
            val rows = ArrayList<Int>()
            var widest = 0
            var from = 0
            while (from <= text.length) {
                val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
                widest = max(widest, end - from)
                if (piece.isWrapped) CodeWrap.starts(text, from, end, piece.columns).forEach { rows += it } else rows += from
                from = end + 1
            }
            val width = if (piece.isWrapped) minWidth else max(minWidth, ceil(widest * ink.advance).toInt())
            return CellPlate(look, piece, rows.toIntArray(), ink, width)
        }
    }
}

/** `.dbody`: the lines of a patch with numbers, signs, stripes and the words that differ. */
internal class DiffPlate private constructor(private val look: Look, private val lines: List<DiffLine>, width: Int) :
    Recorded(width, lines.size * look.diffText.line) {
    private val number = look.px(28f).toFloat()
    private val sign = look.px(39f).toFloat()
    private val start = look.px(TEXT).toFloat()

    override fun paint(c: Canvas) {
        val pens = look.pens.get()!!
        stripes(c, pens)
        for ((i, line) in lines.withIndex()) line(c, pens, line, i * look.diffText.line)
    }

    /** Neighbouring lines of one kind are one rectangle: no seams at fractional positions. */
    private fun stripes(c: Canvas, pens: Pens) {
        var i = 0
        while (i < lines.size) {
            var j = i + 1
            while (j < lines.size && lines[j].kind == lines[i].kind) j++
            backOf(lines[i].kind)?.let {
                pens.fill.color = it.toArgb()
                c.drawRect(0f, (i * look.diffText.line).toFloat(), width.toFloat(), (j * look.diffText.line).toFloat(), pens.fill)
            }
            i = j
        }
    }

    private fun line(c: Canvas, pens: Pens, line: DiffLine, top: Int) {
        val colors = look.theme.code.diff
        val y = (top + look.diffText.baseline).toFloat()
        val mark = when (line.kind) {
            DiffKind.Added -> colors.addText
            DiffKind.Removed -> colors.delText
            else -> look.theme.text.tertiary
        }
        if (line.number > 0) {
            pens.number.color = mark.toArgb()
            pens.number.textAlign = Paint.Align.RIGHT
            c.drawText(line.number.toString(), number, y, pens.number)
        }
        if (line.kind == DiffKind.Added || line.kind == DiffKind.Removed) {
            pens.diff.color = mark.toArgb()
            pens.diff.textAlign = Paint.Align.CENTER
            c.drawText(if (line.kind == DiffKind.Added) "+" else "−", sign, y, pens.diff)
            pens.diff.textAlign = Paint.Align.LEFT
            if (line.to > line.from) marked(c, pens, line, top)
        }
        if (line.text.isBlank()) return
        pens.diff.color = (if (line.kind == DiffKind.Hunk) look.theme.text.tertiary else look.theme.text.primary).toArgb()
        c.drawText(line.text, start, y, pens.diff)
    }

    private fun marked(c: Canvas, pens: Pens, line: DiffLine, top: Int) {
        val colors = look.theme.code.diff
        val x = start + pens.diff.measureText(line.text, 0, line.from)
        val m = pens.diff.fontMetrics
        val base = top + look.diffText.baseline
        pens.fill.color = (if (line.kind == DiffKind.Added) colors.addWord else colors.delWord).toArgb()
        val r = look.px(3f).toFloat()
        c.drawRoundRect(x, base + m.ascent, x + pens.diff.measureText(line.text, line.from, line.to), base + m.descent, r, r, pens.fill)
    }

    private fun backOf(kind: DiffKind): Color? = when (kind) {
        DiffKind.Added -> look.theme.code.diff.addBg
        DiffKind.Removed -> look.theme.code.diff.delBg
        else -> null
    }

    companion object {
        /** Number 30, sign 18. */
        private const val TEXT = 48f
        private const val END = 12f

        fun of(look: Look, lines: List<DiffLine>, minWidth: Int): DiffPlate {
            val plain = lines.map { if (it.text.indexOf('\t') < 0) it else DiffLine(it.kind, it.number, CodeWrap.withoutTabs(it.text)) }
            val widest = plain.maxOfOrNull { if (CodeWrap.isCells(it.text)) it.text.length * look.diffText.advance else look.diffText.width(it.text) } ?: 0f
            return DiffPlate(look, plain, max(minWidth, ceil(widest).toInt() + look.px(TEXT + END)))
        }
    }
}
