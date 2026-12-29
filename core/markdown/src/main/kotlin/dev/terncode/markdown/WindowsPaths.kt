package dev.terncode.markdown

import org.commonmark.node.SourceSpan
import org.commonmark.parser.SourceLine
import org.commonmark.parser.SourceLines

/**
 * CommonMark reads the `\.` in `C:\me\.t3\shot.png` as an escape and drops the backslash. The official client keeps
 * every backslash of a word that starts as a drive path, in prose and in link destinations, until the next space
 * (`.t3ref/packages/shared/src/markdownWindowsPaths.ts`, behaviour only). Here those backslashes are doubled before
 * the inline parser sees them, outside code spans. Network paths (`\\host\share`) are left as they are.
 */
internal object WindowsPaths {
    fun escaped(lines: SourceLines): SourceLines {
        if (lines.lines.none { hasDrive(it.content) }) return lines
        val out = SourceLines()
        // A code span may go over a line's end.
        val code = CodeSpans(lines)
        for (line in lines.lines) {
            out.addLine(if (hasDrive(line.content)) longer(line, escaped(line.content, code)) else line)
            code.next(line.content.length + 1)
        }
        return out
    }

    /** The library takes parts of the span by positions in the text, so the span has to be as long. Nothing reads it. */
    private fun longer(line: SourceLine, content: String): SourceLine {
        val span = line.sourceSpan ?: return SourceLine.of(content, null)
        return SourceLine.of(content, SourceSpan.of(span.lineIndex, span.columnIndex, span.inputIndex, content.length))
    }

    private fun hasDrive(line: CharSequence): Boolean {
        for (at in 1 until line.length - 1) if (line[at] == ':' && isDrive(line, at - 1)) return true
        return false
    }

    /** `X:\` or `X:/` at [at], not inside a longer word. */
    private fun isDrive(line: CharSequence, at: Int): Boolean {
        if (at + 2 >= line.length || line[at + 1] != ':' || !isLetter(line[at])) return false
        if (line[at + 2] != '\\' && line[at + 2] != '/') return false
        return at == 0 || !(isLetter(line[at - 1]) || line[at - 1] in '0'..'9' || line[at - 1] == '_')
    }

    private fun isLetter(char: Char) = char in 'a'..'z' || char in 'A'..'Z'

    private fun escaped(line: CharSequence, code: CodeSpans): String {
        val out = StringBuilder(line.length + 8)
        var inPath = false
        var at = 0
        while (at < line.length) {
            val char = line[at]
            if (char == ' ' || char == '\t') inPath = false else if (!inPath && isDrive(line, at)) inPath = true
            out.append(char)
            at++
            if (char != '\\' || !inPath || code.covers(at - 1)) continue
            out.append('\\')
            // The second of two: `C:\\a` is written with both, and stays so.
            if (at < line.length && line[at] == '\\') { out.append("\\\\"); at++ }
        }
        return out.toString()
    }

    /** Where the code spans of a paragraph are, by its joined text. */
    private class CodeSpans(lines: SourceLines) {
        private val text = lines.content
        private val spans = ArrayList<IntRange>()
        private var line = 0

        init {
            // A run of n backticks closes at the next run of n; one that has no partner is remembered, so it is not looked for again.
            val hopeless = HashSet<Int>()
            var at = 0
            while (at < text.length) {
                if (text[at] == '\\') { at += 2; continue }
                if (text[at] != '`') { at++; continue }
                val length = run(at)
                val end = if (length in hopeless) -1 else close(at + length, length)
                if (end < 0) hopeless += length else spans += at until end
                at = if (end < 0) at + length else end
            }
        }

        fun next(length: Int) { line += length }

        fun covers(column: Int): Boolean = spans.any { line + column in it }

        private fun run(from: Int): Int {
            var to = from
            while (to < text.length && text[to] == '`') to++
            return to - from
        }

        private fun close(from: Int, length: Int): Int {
            var at = text.indexOf('`', from)
            while (at >= 0) {
                val run = run(at)
                if (run == length) return at + run
                at = text.indexOf('`', at + run)
            }
            return -1
        }
    }
}
