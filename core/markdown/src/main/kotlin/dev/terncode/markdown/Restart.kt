package dev.terncode.markdown

/** An open quote or list item, as the parser sees it. */
internal class Level(val parent: Level?, val kind: LevelKind, val marker: Char, val markerIndent: Int, val contentIndent: Int, val number: Long) {
    val depth: Int = if (parent == null) 1 else parent.depth + 1
}

/** A leaf that goes on over the point where parsing starts again. */
internal sealed class OpenLeaf {
    /** [index] of the next chunk. */
    class Code(val fence: Fence, val char: Char, val length: Int, val indent: Int, val index: Int) : OpenLeaf()

    /** [rows] of the body that are already in chunks. */
    class Table(val group: Long, val head: TableHead, val index: Int, val rows: Int) : OpenLeaf()
}

/**
 * A point in the source where parsing can start again: the beginning of a line that, whatever comes after it, begins
 * a new leaf (or a new chunk of one) with [level] the innermost quote or item already open around it.
 *
 * The parser is brought into that state by a few made-up lines before the text: for each open quote or item one with
 * its marker and an empty heading (thrown away later; a rule would not do, `* ***` is one rule, and the markers cannot
 * share a line, where the indent of one would count as part of the one before it), then the opening fence or the head
 * of the table.
 */
internal class Restart(val offset: Int, val level: Level?, val frame: Frame, val listNumber: Long, val leaf: OpenLeaf?) {
    private val lead: String = lead()

    /** Rows, with the head, that the limit on tables has to count. */
    val tableRows: Int get() = if (leaf is OpenLeaf.Table) leaf.rows else 0

    val leadLength: Int get() = lead.length

    fun source(text: String): String = if (lead.isEmpty()) text.substring(offset) else lead + text.substring(offset)

    private fun lead(): String {
        if (level == null && leaf == null) return ""
        val out = StringBuilder()
        markers(level, out)
        when (leaf) {
            null -> Unit
            is OpenLeaf.Code -> {
                continuation(level, out)
                repeat(leaf.indent) { out.append(' ') }
                repeat(leaf.length) { out.append(leaf.char) }
                out.append('\n')
            }
            is OpenLeaf.Table -> table(leaf, out)
        }
        return out.toString()
    }

    private fun table(leaf: OpenLeaf.Table, out: StringBuilder) {
        continuation(level, out)
        repeat(leaf.head.columns) { out.append("|a") }
        out.append("|\n")
        continuation(level, out)
        // The alignments are taken from the head that is kept.
        repeat(leaf.head.columns) { out.append("|-") }
        out.append("|\n")
    }

    private fun markers(level: Level?, out: StringBuilder) {
        if (level == null) return
        markers(level.parent, out)
        continuation(level.parent, out)
        if (level.kind == LevelKind.QUOTE) out.append("> ") else item(level, out)
        out.append("#\n")
    }

    private fun item(level: Level, out: StringBuilder) {
        repeat(level.markerIndent) { out.append(' ') }
        var width = level.contentIndent - level.markerIndent
        if (level.marker == '.' || level.marker == ')') {
            // Digits, so that one to four spaces are left: more would be code.
            repeat(maxOf(1, width - 5)) { out.append('1'); width-- }
        }
        out.append(level.marker)
        repeat(width - 1) { out.append(' ') }
    }

    private fun continuation(level: Level?, out: StringBuilder) {
        if (level == null) return
        continuation(level.parent, out)
        if (level.kind == LevelKind.QUOTE) out.append("> ") else repeat(level.contentIndent) { out.append(' ') }
    }

    companion object {
        /** Deeper, the filler could itself fall under the limit on open blocks. */
        const val MAX_DEPTH = 16

        private val BEGIN = Restart(0, null, Frame.NONE, -1, null)
        private val AFTER_MARK = Restart(1, null, Frame.NONE, -1, null)

        /** A byte-order mark is not part of the text. */
        fun begin(text: String): Restart = if (text.startsWith('﻿')) AFTER_MARK else BEGIN
    }
}
