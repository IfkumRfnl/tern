// The list markers and quote bars are those of the official app, whose Markdown is drawn by react-native-enriched-markdown
// (its Android spans for list items and block quotes; pingdotgg/enriched-markdown cc403e2, MIT, see NOTICE).
package dev.terncode.feature.thread.text

import android.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.terncode.feature.thread.model.Nest
import dev.terncode.markdown.LevelKind
import kotlin.math.max

/** Where the content of an item stands in it, in pixels: its [top] and [bottom], and the [baseline] and text [size] of its first line. */
internal class Line(val top: Float, val bottom: Float, val baseline: Float, val size: Float)

/**
 * What the lists and quotes around a block draw beside it: a bar for each quote, a marker for each list item that begins
 * here. A bar starts at the top of its item where the quote goes on from the block above, so the pieces join.
 */
internal class NestPlate(private val look: Look, private val nest: Nest, height: Int, private val at: Line) : Recorded(widthOf(look, nest), height) {
    private val unit = look.density.density
    private val ink = look.body.paint

    override fun paint(c: Canvas) {
        val pens = look.pens.get()!!
        var x = 0
        for (level in 0 until nest.depth) {
            val kind = nest.kind(level)
            val wide = look.indentOf(kind)
            val from = x.coerceAtMost(max(0, look.room / 2 - wide)).toFloat()
            val opens = nest.opens(level)
            when (kind) {
                LevelKind.QUOTE -> bar(c, pens, from, if (opens) at.top else 0f, nest.alert(level)?.let(look::colorOf) ?: look.theme.stroke.strong)
                LevelKind.BULLET -> if (opens) bullet(c, pens, from, bulletsAbove(level))
                LevelKind.ORDERED -> if (opens) number(c, from + wide, nest.number(level))
                LevelKind.TASK_OPEN, LevelKind.TASK_DONE -> if (opens) box(c, pens, from, kind == LevelKind.TASK_DONE)
            }
            x += wide
        }
    }

    private fun bulletsAbove(level: Int) = (0 until level).count { nest.kind(it) != LevelKind.QUOTE }

    private fun bar(c: Canvas, pens: Pens, x: Float, top: Float, color: Color) {
        pens.fill.color = color.toArgb()
        c.drawRect(x, top, x + BAR * unit, at.bottom, pens.fill)
    }

    /** A disc, a ring in a list inside another, a square below that. */
    private fun bullet(c: Canvas, pens: Pens, x: Float, depth: Int) {
        val r = BULLET * unit
        val cx = x + BULLET_X * unit
        val cy = at.baseline - at.size * X_HEIGHT
        val color = look.theme.text.primary.toArgb()
        pens.fill.color = color
        when (depth) {
            0 -> c.drawCircle(cx, cy, r, pens.fill)
            1 -> {
                pens.stroke.color = color
                pens.stroke.strokeWidth = r * RING
                c.drawCircle(cx, cy, r * (1 - RING / 2), pens.stroke)
            }
            else -> c.drawRect(cx - r * SQUARE, cy - r * SQUARE, cx + r * SQUARE, cy + r * SQUARE, pens.fill)
        }
    }

    /** Its period stands before the words, so the words of 9 and 10 begin at one place. */
    private fun number(c: Canvas, right: Float, number: Long) {
        val text = "$number."
        c.drawText(text, right - NUMBER_GAP * unit - ink.measureText(text), at.baseline, ink)
    }

    private fun box(c: Canvas, pens: Pens, x: Float, done: Boolean) {
        val side = BOX * unit
        val top = at.baseline - at.size * CAP_HEIGHT - side / 2
        val r = BOX_ROUND * unit
        if (!done) {
            val line = LINE * unit
            pens.stroke.color = look.theme.text.tertiary.toArgb()
            pens.stroke.strokeWidth = line
            c.drawRoundRect(x + line / 2, top + line / 2, x + side - line / 2, top + side - line / 2, r, r, pens.stroke)
            return
        }
        pens.fill.color = look.theme.accent.fill.toArgb()
        c.drawRoundRect(x, top, x + side, top + side, r, r, pens.fill)
        pens.stroke.color = look.theme.accent.onFill.toArgb()
        pens.stroke.strokeWidth = CHECK * unit
        c.drawLines(FloatArray(CHECK_AT.size) { i -> CHECK_AT[i] * side + if (i % 2 == 0) x else top }, pens.stroke)
    }

    companion object {
        private const val BAR = 2f
        private const val BULLET = 3f
        private const val BULLET_X = 5f
        private const val RING = 0.4f
        private const val SQUARE = 0.85f
        private const val NUMBER_GAP = 6f
        private const val BOX = 16f
        private const val BOX_ROUND = 4f
        private const val LINE = 1.5f
        private const val CHECK = 1.8f

        /** The middle of small and of capital letters above the baseline, for a text size of 1. */
        private const val X_HEIGHT = 0.3f
        private const val CAP_HEIGHT = 0.36f

        /** The two strokes of the check, in parts of the box. */
        private val CHECK_AT = floatArrayOf(0.27f, 0.52f, 0.44f, 0.69f, 0.43f, 0.69f, 0.74f, 0.33f)

        /** What the levels take from the line; deep nesting leaves at least half of it to the words. */
        fun widthOf(look: Look, nest: Nest): Int {
            var x = 0
            for (level in 0 until nest.depth) x += look.indentOf(nest.kind(level))
            return x.coerceAtMost(look.room / 2)
        }
    }
}
