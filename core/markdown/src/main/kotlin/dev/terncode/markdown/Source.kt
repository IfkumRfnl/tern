package dev.terncode.markdown

import org.commonmark.node.Node

/** Positions in the message, for nodes whose positions count from the start of what was parsed. */
internal class Source(private val text: String, from: Restart) {
    private val shift = from.offset - from.leadLength

    /** Start of the last line, which has no line end yet, so what it begins may still change. */
    val unfinished: Int = unfinished()

    private fun unfinished(): Int {
        var at = text.length
        while (at > 0 && text[at - 1] != '\n' && text[at - 1] != '\r') at--
        return at
    }

    /** Of the line that [node] begins in. */
    fun lineStart(node: Node): Int {
        val span = node.sourceSpans[0]
        return shift + span.inputIndex - span.columnIndex
    }

    /** Where [node] begins in its line. */
    fun start(node: Node): Int = shift + node.sourceSpans[0].inputIndex

    fun end(node: Node): Int = node.sourceSpans.let { spans -> shift + spans[spans.size - 1].inputIndex + spans[spans.size - 1].length }

    /** The raw text of [node] without the markers around it. */
    fun raw(node: Node): String = node.sourceSpans.joinToString("\n") { text.substring(shift + it.inputIndex, shift + it.inputIndex + it.length) }

    fun startsWith(prefix: String, at: Int): Boolean = text.startsWith(prefix, at)

    /** The line after the one that [at] is in, or the length of the text. */
    fun nextLine(at: Int): Int {
        var to = at
        while (to < text.length && text[to] != '\n' && text[to] != '\r') to++
        if (to < text.length && text[to] == '\r' && to + 1 < text.length && text[to + 1] == '\n') to++
        return minOf(to + 1, text.length)
    }

    /** Whether the line before [line] is empty, not counting quote markers. */
    fun gapBefore(line: Int): Boolean {
        var at = line - 1
        if (at < 0 || (text[at] != '\n' && text[at] != '\r')) return false
        if (text[at] == '\n' && at > 0 && text[at - 1] == '\r') at--
        while (at > 0 && (text[at - 1] == ' ' || text[at - 1] == '\t' || text[at - 1] == '>')) at--
        return at == 0 || text[at - 1] == '\n' || text[at - 1] == '\r'
    }
}
