package dev.terncode.feature.review

import android.content.res.Resources
import android.graphics.Paint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.terncode.design.tokens.Fonts
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.diff.LineKind
import dev.terncode.markdown.highlight.Inks
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The paints and sizes of `.dbody`. Main thread. */
internal class Pens(val theme: Theme, density: Density, res: Resources) {
    private val text = pen(res, density, 13f)
    private val number = pen(res, density, 12f).apply { textAlign = Paint.Align.RIGHT }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val round = with(density) { 3.dp.toPx() }
    private val numberEnd = with(density) { 36.dp.toPx() }
    private val signAt = with(density) { 43.dp.toPx() }

    /** Where the words begin. */
    val start = with(density) { 56.dp.toPx() }
    private val end = with(density) { 16.dp.toPx() }
    val line = ceil(with(density) { 19.sp.toPx() }).toInt()
    private val baseline = text.fontMetrics.let { ((line - (it.descent - it.ascent)) / 2 - it.ascent).roundToInt().toFloat() }
    private val advance = text.measureText("0")

    private fun pen(res: Resources, density: Density, size: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fonts.code(res, 400)
        textSize = with(density) { size.sp.toPx() }
        fontFeatureSettings = Type.CODE_FEATURES
    }

    fun reach(columns: Int, width: Float) = maxOf(0f, start + columns * advance + end - width)

    /** Where each row of a wrapped line begins, in a list [width] wide; a line too narrow to wrap is one row. */
    fun rows(l: LineText, width: Float): IntArray {
        val room = width - start - end
        if (l.text.isEmpty() || room < advance) return ONE_ROW
        val starts = ArrayList<Int>()
        var at = 0
        while (at < l.text.length) {
            starts += at
            val fits = if (l.isCells) (room / advance).toInt() else text.breakText(l.text, at, l.text.length, true, room, null)
            at += maxOf(1, fits)
        }
        return starts.toIntArray()
    }

    /** A line on the rows [starts] gives, one under another; its number and sign on the first. */
    fun DrawScope.drawWrapped(l: LineText, kind: LineKind, n: Int, starts: IntArray, runs: IntArray? = null) {
        drawLine(l, kind, n, 0f, runs, starts.getOrElse(1) { l.text.length })
        val right = size.width - end + round
        for (r in 1 until starts.size) {
            val from = starts[r]
            val to = starts.getOrElse(r + 1) { l.text.length }
            translate(top = r * line.toFloat()) {
                clipRect(left = start - round, top = 0f, right = right, bottom = line.toFloat()) { words(l, kind, width(l, 0, from), runs, from, to) }
            }
        }
    }

    /** [upTo]: of a wrapped line, where its first row ends. */
    fun DrawScope.drawLine(l: LineText, kind: LineKind, n: Int, x: Float, runs: IntArray? = null, upTo: Int = l.text.length) {
        val colors = theme.code.diff
        val back = when (kind) {
            LineKind.Added -> colors.addBg
            LineKind.Removed -> colors.delBg
            LineKind.Same -> null
        }
        if (back != null) drawRect(back)
        val mark = when (kind) {
            LineKind.Added -> colors.addText
            LineKind.Removed -> colors.delText
            LineKind.Same -> theme.text.tertiary
        }
        if (upTo < l.text.length) clipRect(left = start - round, top = 0f, right = size.width - end + round, bottom = line.toFloat()) { words(l, kind, x, runs, 0, upTo) }
        else clipRect(left = start - round) { words(l, kind, x, runs) }
        val c = drawContext.canvas.nativeCanvas
        number.color = mark.toArgb()
        if (n > 0) c.drawText(n.toString(), numberEnd, baseline, number)
        if (kind != LineKind.Same) {
            text.color = mark.toArgb()
            c.drawText(if (kind == LineKind.Added) "+" else "−", signAt, baseline, text)
        }
    }

    private fun DrawScope.words(l: LineText, kind: LineKind, x: Float, runs: IntArray?, lo: Int = 0, hi: Int = l.text.length) {
        if (l.text.isEmpty()) return
        val c = drawContext.canvas.nativeCanvas
        if (l.to > l.from) {
            val left = start - x + width(l, 0, l.from)
            val m = text.fontMetrics
            fill.color = (if (kind == LineKind.Added) theme.code.diff.addWord else theme.code.diff.delWord).toArgb()
            c.drawRoundRect(left, baseline + m.ascent, left + width(l, l.from, l.to), baseline + m.descent, round, round, fill)
        }
        text.color = theme.text.primary.toArgb()
        // Only what is on screen: a long line costs what a short one does.
        val first = maxOf(lo, if (l.isCells) (x / advance).toInt().coerceIn(0, l.text.length) else 0)
        val last = minOf(hi, if (l.isCells) minOf(l.text.length, first + (size.width / advance).toInt() + 2) else l.text.length)
        if (runs == null || runs.isEmpty()) return piece(l, first, last, x)
        var from = 0
        for (r in 0 until runs.size / 2) {
            val to = minOf(runs[r * 2], l.text.length)
            if (to > first && from < last) {
                text.color = (inkOf(runs[r * 2 + 1]) ?: theme.text.primary).toArgb()
                piece(l, maxOf(from, first), minOf(to, last), x)
            }
            from = to
        }
        if (from < last) {
            text.color = theme.text.primary.toArgb()
            piece(l, maxOf(from, first), last, x)
        }
    }

    private fun DrawScope.piece(l: LineText, from: Int, to: Int, x: Float) {
        if (to > from) drawContext.canvas.nativeCanvas.drawText(l.text, from, to, start - x + width(l, 0, from), baseline, text)
    }

    /** As the file viewer colours code. */
    private fun inkOf(kind: Int): Color? = Inks.of(kind, theme.dark).let { if (it == 0) null else Color(it) }

    private fun width(l: LineText, from: Int, to: Int) = if (l.isCells) (to - from) * advance else text.measureText(l.text, from, to)
}

private val ONE_ROW = intArrayOf(0)

internal fun Theme.countColors(): Pair<Color, Color> = status.success to status.dangerText
