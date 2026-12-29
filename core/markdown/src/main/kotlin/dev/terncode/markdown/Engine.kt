package dev.terncode.markdown

import org.commonmark.ext.autolink.AutolinkExtension
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.task.list.items.TaskListItemsExtension
import org.commonmark.internal.InlineParserImpl
import org.commonmark.node.CustomNode
import org.commonmark.node.DefinitionMap
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.Node
import org.commonmark.node.SoftLineBreak
import org.commonmark.parser.IncludeSourceSpans
import org.commonmark.parser.InlineParser
import org.commonmark.parser.InlineParserContext
import org.commonmark.parser.Parser
import org.commonmark.parser.SourceLines

/**
 * commonmark-java with our limits, and with the link definitions of text that is not parsed again. One thread at a
 * time. Uses two classes from the library's internal packages (the inline parser and the table parser) to put a
 * limit around them; the library's version is fixed.
 */
internal class Engine(gfm: Boolean) {
    /** Definitions before the text that is parsed. The first definition of a label wins, so these do. */
    private var earlier = DefinitionMap(LinkReferenceDefinition::class.java)

    /** Labels that were looked up and are not in [earlier]: a definition that comes later can change the text. */
    val openLabels = LinkedHashSet<String>()

    private val tables = GuardedTables()
    private val parser: Parser = Parser.builder()
        .includeSourceSpans(IncludeSourceSpans.BLOCKS)
        .maxOpenBlockParsers(Limits.BLOCK_DEPTH)
        .maxInlineNesting(Limits.INLINE_DEPTH)
        .inlineParserFactory { GuardedInlines(Lookup(it)) }
        .apply {
            if (!gfm) return@apply
            customBlockParserFactory(tables)
            extensions(listOf(StrikethroughExtension.create(), TaskListItemsExtension.create(), AutolinkExtension.create()))
        }
        .build()

    fun parse(source: String, tableRows: Int): Node {
        openLabels.clear()
        tables.rowsBefore = tableRows
        return parser.parse(source)
    }

    fun define(definition: LinkReferenceDefinition) { earlier.putIfAbsent(definition.label, definition) }
    fun isDefined(label: String): Boolean = earlier[label] != null
    fun forget() { earlier = DefinitionMap(LinkReferenceDefinition::class.java) }

    private inner class Lookup(private val inner: InlineParserContext) : InlineParserContext by inner {
        override fun <D> getDefinition(type: Class<D>, label: String): D? {
            if (type != LinkReferenceDefinition::class.java) return inner.getDefinition(type, label)
            @Suppress("UNCHECKED_CAST")
            return find(label) as D?
        }

        @Deprecated("Deprecated in the library")
        override fun getLinkReferenceDefinition(label: String): LinkReferenceDefinition? = find(label)

        private fun find(label: String): LinkReferenceDefinition? {
            earlier[label]?.let { return it }
            openLabels += label
            return inner.getDefinition(LinkReferenceDefinition::class.java, label)
        }
    }
}

/** Text over a limit. Not a Text node, so no extension looks into it. */
internal class PlainNode(val literal: String) : CustomNode()

private class GuardedInlines(context: InlineParserContext) : InlineParser {
    private val inner = InlineParserImpl(context)

    override fun parse(lines: SourceLines, node: Node) {
        if (isTooMuch(lines)) keep(lines, node) else inner.parse(WindowsPaths.escaped(lines), node)
    }

    private fun isTooMuch(lines: SourceLines): Boolean {
        var length = 0
        var marks = 0
        for (line in lines.lines) {
            val content = line.content
            length += content.length
            if (length > Limits.INLINE_LENGTH) return true
            for (at in content.indices) if (isMark(content[at])) marks++
        }
        return marks > Limits.INLINE_MARKS
    }

    private fun isMark(char: Char) = when (char) {
        '*', '_', '~', '[', '`', '<', '&' -> true
        else -> false
    }

    private fun keep(lines: SourceLines, node: Node) {
        for (line in lines.lines) {
            if (node.lastChild is PlainNode) node.appendChild(SoftLineBreak())
            node.appendChild(PlainNode(line.content.toString().trim(' ', '\t')))
        }
    }
}
