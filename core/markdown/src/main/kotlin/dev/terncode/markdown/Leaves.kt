package dev.terncode.markdown

import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading as HeadingNode
import org.commonmark.node.HtmlBlock
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.Node
import org.commonmark.node.Paragraph as ParagraphNode
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.Text
import org.commonmark.node.ThematicBreak

/** Leaf nodes of the tree to blocks. */
internal class Leaves(private val pass: Pass, private val source: Source, private val options: MarkdownOptions, private val inlines: Inlines) {
    private val code = CodeLeaves(pass, source, options)
    private val tables = TableLeaves(pass, source, inlines)

    fun leaf(node: Node) {
        val line = source.lineStart(node)
        val at = pass.start(line)
        val gap = source.gapBefore(at)
        val isApart = at != line || gap || !continuesParagraph(node)
        // A table whose delimiter row is not finished is at least a paragraph from the same line on.
        pass.candidate(at, ready = isApart)
        val key = key(at)
        when (node) {
            is ParagraphNode -> paragraph(node, key, gap)
            is HeadingNode -> pass.emit(Heading(key, pass.frame(), gap, node.level, inlines.text(node.firstChild)))
            is ThematicBreak -> pass.emit(Rule(key, pass.frame(), gap))
            is HtmlBlock -> html(node, key, gap)
            is FencedCodeBlock -> code.fenced(node, line, key, gap)
            is IndentedCodeBlock -> code.indented(node, line, key, gap)
            is TableBlock -> tables.table(node, key, gap)
        }
    }

    /**
     * Definitions and the text after them began as one paragraph, and so did the text before a table and its head.
     * Such a line alone could be read otherwise (`7. a | b` is no list item inside a paragraph).
     */
    private fun continuesParagraph(node: Node): Boolean =
        node.previous is LinkReferenceDefinition || (node is TableBlock && node.previous is ParagraphNode)

    fun resumed(node: Node, leaf: OpenLeaf) {
        when (leaf) {
            is OpenLeaf.Code -> code.resumed(node as FencedCodeBlock, leaf)
            is OpenLeaf.Table -> tables.resumed(node as TableBlock, leaf)
        }
    }

    private fun html(node: HtmlBlock, key: Long, gap: Boolean) {
        if (!options.html || node.literal.length > Limits.INLINE_LENGTH) return pass.emit(HtmlText(key, pass.frame(), gap, node.literal.trimEnd('\n')))
        for ((i, part) in HtmlLeaf(node.literal).parts().take(1 shl ORDINAL_BITS).withIndex()) {
            val image = part.image
            pass.emit(if (image != null) ImageBlock(key + i, pass.frame(), gap && i == 0, image, part.words.text) else Paragraph(key + i, pass.frame(), gap && i == 0, part.words))
        }
    }

    /** An item or a quote with nothing in it. */
    fun empty(line: Int) {
        val at = pass.start(line)
        pass.candidate(at, ready = true)
        pass.emit(Paragraph(key(at), pass.frame(), source.gapBefore(at), RichText.EMPTY))
    }

    private fun paragraph(node: ParagraphNode, key: Long, gap: Boolean) {
        if (options.math && source.startsWith("$$", textStart(node)) && code.formula(node, key, gap)) return
        if (!options.ownImages || !hasImage(node)) {
            pass.emit(Paragraph(key, pass.frame(), gap, inlines.text(node.firstChild)))
            return
        }
        pieces(node, key, gap)
    }

    private fun textStart(node: Node): Int {
        var at = source.start(node)
        while (source.startsWith(" ", at)) at++
        return at
    }

    private fun hasImage(node: Node): Boolean {
        var child = node.firstChild
        while (child != null) {
            if (child is Image) return true
            child = child.next
        }
        return false
    }

    /** Pictures that stand alone on their line, or that end the paragraph, are blocks of their own. */
    private fun pieces(node: Node, key: Long, gap: Boolean) {
        var ordinal = 0
        var from = node.firstChild
        var child = node.firstChild
        while (child != null) {
            val next = child.next
            if (child is Image && isBlock(child)) {
                ordinal = textPiece(from, child, key, gap, ordinal)
                pass.emit(ImageBlock(key + ordinal, pass.frame(), gap && ordinal == 0, inlines.target(child), inlines.alt(child)))
                ordinal++
                from = next
            }
            child = next
        }
        textPiece(from, null, key, gap, ordinal)
    }

    private fun textPiece(from: Node?, until: Node?, key: Long, gap: Boolean, ordinal: Int): Int {
        var first = from
        while (first != null && first !== until && isSpace(first)) first = first.next
        if (first == null || first === until) return ordinal
        var last = until
        while (true) {
            val before = (if (last == null) first.parent.lastChild else last.previous) ?: break
            if (before === first || !isSpace(before)) break
            last = before
        }
        pass.emit(Paragraph(key + ordinal, pass.frame(), gap && ordinal == 0, inlines.text(first, last)))
        return ordinal + 1
    }

    private fun isBlock(image: Image): Boolean {
        if (isLineEnd(image.previous, backwards = true) && isLineEnd(image.next, backwards = false)) return true
        var after: Node? = image.next
        while (after != null) {
            if (after !is Image && !isSpace(after)) return false
            after = after.next
        }
        return true
    }

    private fun isLineEnd(node: Node?, backwards: Boolean): Boolean {
        val beyond = if (node is Text && node.literal.isBlank()) (if (backwards) node.previous else node.next) else node
        return beyond == null || beyond is SoftLineBreak || beyond is HardLineBreak
    }

    private fun isSpace(node: Node) = node is SoftLineBreak || node is HardLineBreak || (node is Text && node.literal.isBlank())

    companion object {
        /** Room for the pieces of a paragraph; only one leaf begins on a line. */
        private const val ORDINAL_BITS = 12

        fun key(offset: Int): Long = offset.toLong() shl ORDINAL_BITS
    }
}
