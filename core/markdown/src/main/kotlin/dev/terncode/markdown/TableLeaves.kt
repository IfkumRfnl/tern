package dev.terncode.markdown

import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.node.Node

/** Tables, cut into chunks of rows. */
internal class TableLeaves(private val pass: Pass, private val source: Source, private val inlines: Inlines) {
    fun table(node: TableBlock, key: Long, gap: Boolean) {
        val head = checkNotNull(node.firstChild.firstChild)
        val aligns = ArrayList<Align>()
        var cell = head.firstChild
        while (cell != null) {
            aligns += align(cell as TableCell)
            cell = cell.next
        }
        chunks(node, OpenLeaf.Table(key, TableHead(aligns, row(head)), 0, 0), key, gap)
    }

    fun resumed(node: TableBlock, open: OpenLeaf.Table) = chunks(node, open, Leaves.key(pass.offset), false)

    private fun chunks(node: TableBlock, open: OpenLeaf.Table, firstKey: Long, gap: Boolean) {
        var next: Node? = (node.lastChild as? TableBody)?.firstChild
        val complete = !CodeLeaves.isAtEnd(node)
        var index = open.index
        var done = open.rows
        do {
            val line = if (next == null) pass.offset else source.lineStart(next)
            val isFirst = index == open.index
            if (!isFirst) pass.candidateInside(line, OpenLeaf.Table(open.group, open.head, index, done))
            val rows = ArrayList<TableRow>()
            while (next != null && rows.size < Limits.CHUNK_LINES) {
                rows += row(next)
                next = next.next
            }
            done += rows.size
            val part = Part(index, rows.size, 0, next == null, next == null && complete)
            pass.emit(TableChunk(if (isFirst) firstKey else Leaves.key(line), pass.frame(), gap && isFirst, open.group, open.head, rows, part))
            index++
        } while (next != null)
    }

    /** Without the empty cells at its end, which the library adds to short rows. */
    private fun row(node: Node): TableRow {
        var last = node.lastChild
        while (last != null && last.firstChild == null) last = last.previous
        val cells = ArrayList<RichText>()
        var cell = if (last == null) null else node.firstChild
        while (cell != null) {
            cells += inlines.text(cell.firstChild)
            cell = if (cell === last) null else cell.next
        }
        return TableRow(cells.toTypedArray())
    }

    private fun align(cell: TableCell): Align = when (cell.alignment) {
        TableCell.Alignment.LEFT -> Align.LEFT
        TableCell.Alignment.CENTER -> Align.CENTER
        TableCell.Alignment.RIGHT -> Align.RIGHT
        else -> Align.NONE
    }
}
