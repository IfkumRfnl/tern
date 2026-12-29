package dev.terncode.markdown

import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Node

/** Code, cut into chunks. */
internal class CodeLeaves(private val pass: Pass, private val source: Source, private val options: MarkdownOptions) {
    fun fenced(node: FencedCodeBlock, line: Int, key: Long, gap: Boolean) {
        val info = node.info.orEmpty()
        val drawn = when {
            info.equals("mermaid", ignoreCase = true) -> CodeKind.MERMAID
            info == "math" && options.math -> CodeKind.MATH
            else -> CodeKind.CODE
        }
        val literal = node.literal.orEmpty()
        val kind = if (drawn != CodeKind.CODE && lines(literal) > Limits.DRAWN_LINES) CodeKind.CODE else drawn
        val fence = Fence(key, kind, info)
        val open = OpenLeaf.Code(fence, node.fenceCharacter[0], node.openingFenceLength, node.fenceIndent, 0)
        val complete = node.closingFenceLength != null || !isAtEnd(node)
        if (kind != CodeKind.CODE) {
            emit(key, gap, fence, literal.removeSuffix("\n"), Part(0, lines(literal), 0, last = true, complete = complete))
            return
        }
        chunks(literal, open, source.nextLine(line), key, gap, complete)
    }

    fun resumed(node: FencedCodeBlock, open: OpenLeaf.Code) {
        val complete = node.closingFenceLength != null || !isAtEnd(node)
        chunks(node.literal.orEmpty(), open, pass.offset, Leaves.key(pass.offset), false, complete)
    }

    fun indented(node: IndentedCodeBlock, line: Int, key: Long, gap: Boolean) {
        val open = OpenLeaf.Code(Fence(key, CodeKind.CODE, ""), ' ', 0, 0, 0)
        chunks(node.literal, open, line, key, gap, !isAtEnd(node))
    }

    /** `$$ ... $$` and nothing else. False when the paragraph is something else. */
    fun formula(node: Node, key: Long, gap: Boolean): Boolean {
        val raw = source.raw(node).trim()
        val inner = raw.length - 2 * MARK.length
        if (inner < 1 || !raw.endsWith(MARK) || raw.indexOf(MARK, MARK.length) != raw.length - MARK.length) return false
        val text = raw.substring(MARK.length, raw.length - MARK.length).trim()
        if (text.isEmpty() || lines(text) > Limits.DRAWN_LINES) return false
        emit(key, gap, Fence(key, CodeKind.MATH, "math"), text, Part(0, lines(text) + 1, 0, last = true, complete = true))
        return true
    }

    /** [firstLine] is where the first line of [literal] is in the message. */
    private fun chunks(literal: String, open: OpenLeaf.Code, firstLine: Int, firstKey: Long, gap: Boolean, complete: Boolean) {
        var index = open.index
        var line = firstLine
        var from = 0
        do {
            var to = from
            var count = 0
            var next = line
            while (count < Limits.CHUNK_LINES && to < literal.length) {
                val end = literal.indexOf('\n', to)
                to = if (end < 0) literal.length else end + 1
                next = source.nextLine(next)
                count++
            }
            val isFirst = from == 0
            if (!isFirst && open.length > 0) pass.candidateInside(line, OpenLeaf.Code(open.fence, open.char, open.length, open.indent, index))
            val end = if (to > from && literal[to - 1] == '\n') to - 1 else to
            val isLast = to == literal.length
            val part = Part(index, count, 0, isLast, isLast && complete)
            emit(if (isFirst) firstKey else Leaves.key(line), gap && isFirst, open.fence, literal.substring(from, end), part)
            index++
            from = to
            line = next
        } while (from < literal.length)
    }

    private fun emit(key: Long, gap: Boolean, fence: Fence, text: String, part: Part) {
        pass.emit(CodeChunk(key, pass.frame(), gap, fence, text, part.copy(widest = widest(text))))
    }

    /** Line breaks. */
    private fun lines(text: String): Int {
        var lines = 0
        for (at in text.indices) if (text[at] == '\n') lines++
        return lines
    }

    private fun widest(text: String): Int {
        var widest = 0
        var from = 0
        while (from <= text.length) {
            val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            if (end - from > widest) widest = end - from
            from = end + 1
        }
        return widest
    }

    companion object {
        private const val MARK = "$$"

        /** Nothing follows [node] in the message. */
        fun isAtEnd(node: Node): Boolean {
            var at: Node? = node
            while (at != null) {
                if (at.next != null) return false
                at = at.parent
            }
            return true
        }
    }
}
