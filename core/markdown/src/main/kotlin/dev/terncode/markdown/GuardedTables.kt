package dev.terncode.markdown

import org.commonmark.ext.gfm.tables.internal.TableBlockParser
import org.commonmark.internal.BlockStartImpl
import org.commonmark.parser.SourceLine
import org.commonmark.parser.block.BlockContinue
import org.commonmark.parser.block.BlockParser
import org.commonmark.parser.block.BlockParserFactory
import org.commonmark.parser.block.BlockStart
import org.commonmark.parser.block.MatchedBlockParser
import org.commonmark.parser.block.ParserState

/**
 * The table extension fills short rows up to the width of the header, so a few kilobytes could make a hundred
 * million cells. Here a table has at most [Limits.TABLE_COLUMNS] columns (the official renderer's limit) and ends at
 * [Limits.TABLE_CELLS] cells.
 */
internal class GuardedTables : BlockParserFactory {
    /** Rows of the first table of the next parse that are not in its text. */
    var rowsBefore = 0

    private val inner = TableBlockParser.Factory(null)

    override fun tryStart(state: ParserState, matched: MatchedBlockParser): BlockStart? {
        val start = inner.tryStart(state, matched) as BlockStartImpl? ?: return null
        val columns = cells(state.line.content, state.nextNonSpaceIndex)
        val head = matched.paragraphLines.lines.last().content
        // The library takes a header that is shorter than the delimiter row, and a lone bar as one without cells.
        if (columns > Limits.TABLE_COLUMNS || columns != cells(head, 0) || head.trim() == "|") return null
        val table = Guarded(start.blockParsers.single(), columns, rowsBefore)
        rowsBefore = 0
        // As the extension does: the header is the last line of the paragraph before.
        return BlockStart.of(table).atIndex(start.newIndex).replaceParagraphLines(1)
    }

    /** Bars that are not escaped, without those at the ends, and one. */
    private fun cells(line: CharSequence, start: Int): Int {
        var from = start
        var to = line.length
        while (from < to && (line[from] == ' ' || line[from] == '	')) from++
        while (to > from && (line[to - 1] == ' ' || line[to - 1] == '	')) to--
        if (from < to && line[from] == '|') from++
        if (from < to - 1 && line[to - 1] == '|' && line[to - 2] != '\\') to--
        var cells = 1
        for (at in from until to) if (line[at] == '|' && (at == from || line[at - 1] != '\\')) cells++
        return cells
    }

    private class Guarded(private val inner: BlockParser, private val columns: Int, before: Int) : BlockParser by inner {
        private var lines = before

        private val isFull get() = lines * columns > Limits.TABLE_CELLS

        override fun tryContinue(state: ParserState): BlockContinue? = if (isFull) null else inner.tryContinue(state)
        override fun canHaveLazyContinuationLines(): Boolean = !isFull && inner.canHaveLazyContinuationLines()

        override fun addLine(line: SourceLine) {
            lines++
            inner.addLine(line)
        }
    }
}
