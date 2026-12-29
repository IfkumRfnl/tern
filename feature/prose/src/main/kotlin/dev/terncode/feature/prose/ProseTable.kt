package dev.terncode.feature.prose

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.drawSurface
import dev.terncode.design.text.ColumnWidths
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.tableHead
import dev.terncode.design.tokens.tableLine
import dev.terncode.design.tokens.tableRows
import dev.terncode.markdown.Align
import dev.terncode.markdown.Block
import dev.terncode.markdown.RichText
import dev.terncode.markdown.TableChunk

/** What the pieces of one table share, so that their columns stand under each other: the first piece measures. */
internal class TableShape {
    var least: IntArray? = null
    var natural = IntArray(0)

    /** How high the head is, as drawn. */
    var head by mutableFloatStateOf(0f)

    /** How far it can be moved sideways, and how far it is. */
    var reach = 0
    var x by mutableFloatStateOf(0f)

    companion object {
        /** By the place of each piece in [blocks]. */
        fun of(blocks: List<Block>): Map<Int, TableShape> {
            val all = HashMap<Int, TableShape>()
            blocks.forEachIndexed { i, b -> if (b is TableChunk) all[i] = if (b.part.first) TableShape() else all[i - 1] ?: TableShape() }
            return all
        }
    }
}

/**
 * A table as in a message: its head in bold on a ground of its own, a line between rows. Its columns share the screen
 * ([ColumnWidths]); only a table that cannot be read so moves sideways, inside its card.
 */
@Composable
internal fun Table(theme: Theme, b: TableChunk, shape: TableShape?, words: (RichText) -> AnnotatedString, modifier: Modifier) {
    val own = remember(b) { shape ?: TableShape() }
    val columns = b.head.columns
    val rows = remember(b) { if (b.part.first) listOf(b.head.cells) + b.rows else b.rows }
    val scroll = rememberScrollableState { d ->
        val before = own.x
        own.x = (before - d).coerceIn(0f, own.reach.toFloat())
        before - own.x
    }
    val line = theme.tableLine
    Layout(
        content = {
            rows.forEachIndexed { i, row ->
                val isHead = i == 0 && b.part.first
                for (c in 0 until columns) {
                    val align = when (b.head.aligns[c]) {
                        Align.RIGHT -> TextAlign.End
                        Align.CENTER -> TextAlign.Center
                        else -> TextAlign.Start
                    }
                    val style = if (isHead) Head.copy(color = theme.text.primary, textAlign = align) else Cell.copy(color = theme.text.primary, textAlign = align)
                    BasicText(remember(words, row, c) { words(row[c]) }, style = style)
                }
            }
            repeat(rows.size) { Spacer(Modifier.drawBehind { drawRect(line) }) }
        },
        modifier.wrapContentWidth(Alignment.Start).drawWithContent {
            // Longer than the piece at the ends that are not the table's: cut off there.
            val r = Radius.input.toPx()
            val from = if (b.part.first) 0f else -2 * r
            val to = if (b.part.last) size.height else size.height + 2 * r
            clipRect {
                val area = Size(size.width, to - from)
                drawSurface(theme.tableRows, theme.edge, r, Offset(0f, from), area)
                if (b.part.first) clipRect(bottom = own.head) { drawSurface(theme.tableHead, theme.edge, r, Offset(0f, from), area) }
                this@drawWithContent.drawContent()
            }
        }.scrollable(scroll, Orientation.Horizontal),
    ) { all, constraints ->
        val side = 12.dp.roundToPx()
        val pad = 9.dp.roundToPx()
        val thin = 1.dp.roundToPx().coerceAtLeast(1)
        val texts = all.subList(0, rows.size * columns)
        if (b.part.first || own.least == null) {
            fun most(of: (Measurable) -> Int) = IntArray(columns) { c -> rows.indices.maxOf { of(texts[it * columns + c]) } }
            own.natural = most { it.maxIntrinsicWidth(Constraints.Infinity) + 1 }
            val word = most { it.minIntrinsicWidth(Constraints.Infinity) + 1 }
            own.least = IntArray(columns) { ColumnWidths.least(own.natural[it], word[it], ColumnWidths.SOME.dp.roundToPx(), ColumnWidths.MOST.dp.roundToPx()) }
        }
        val gaps = 2 * side * columns
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else own.natural.sum() + gaps
        val widths = ColumnWidths.of(own.least!!, own.natural, (room - gaps).coerceAtLeast(0), ColumnWidths.WIDE.dp.roundToPx())
        val whole = widths.sum() + gaps
        val shown = minOf(room, whole)
        own.reach = whole - shown
        val cells = texts.mapIndexed { i, m -> m.measure(Constraints.fixedWidth(widths[i % columns])) }
        val lines = all.subList(texts.size, all.size).map { it.measure(Constraints.fixed(whole, thin)) }
        val heights = rows.indices.map { r -> (0 until columns).maxOf { cells[r * columns + it].height } + 2 * pad + thin }
        if (b.part.first) own.head = heights[0].toFloat()
        // Nothing follows the last row, so no line does.
        val height = heights.sum() - if (b.part.last) thin else 0
        layout(shown, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            val left = -own.x.coerceAtMost(own.reach.toFloat()).toInt()
            var y = 0
            for (r in rows.indices) {
                var x = left + side
                for (c in 0 until columns) {
                    cells[r * columns + c].place(x, y + pad)
                    x += widths[c] + 2 * side
                }
                y += heights[r]
                if (r + 1 < rows.size || !b.part.last) lines[r].place(left, y - thin)
            }
        }
    }
}

private val Cell = Type.ui(14f, 20f, 400)
private val Head = Type.ui(14f, 20f, 600)
