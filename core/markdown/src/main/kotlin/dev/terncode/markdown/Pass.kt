package dev.terncode.markdown

import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.task.list.items.TaskListItemMarker
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HtmlBlock
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.ListBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph as ParagraphNode
import org.commonmark.node.Heading as HeadingNode
import org.commonmark.node.ThematicBreak

/**
 * One parse of [text] from [from] to its end: the blocks, the link definitions, and the last point at which the next
 * parse can start ([restart], with the number of blocks before it).
 */
internal class Pass(private val text: String, private val from: Restart, private val options: MarkdownOptions, private val inlines: Inlines) {
    val blocks = ArrayList<Block>()
    val definitions = ArrayList<LinkReferenceDefinition>()
    val definitionOffsets = IntArrayList()
    var restart: Restart? = null
        private set
    var restartBlock = 0
        private set

    /** Where the text that is parsed begins. */
    val offset: Int get() = from.offset

    private val source = Source(text, from)
    private val leaves = Leaves(this, source, options, inlines)
    private val depth = from.level?.depth ?: 0

    // What is open around the next leaf, and whether its markers are still to be drawn.
    private var level: Level? = null
    private var frame = Frame.NONE
    private var settledLevel: Level? = null
    private var settledFrame = Frame.NONE

    /** Line of the outermost quote or item that the next leaf opens, or -1. */
    private var opening = -1
    private var openingNumber = -1L

    fun run(engine: Engine): Pass {
        val document = engine.parse(from.source(text), from.tableRows)
        if (depth == 0) children(document, null) else lead(document, 1)
        return this
    }

    /** Down through the made-up quotes and items, which are the first of everything, each after a made-up heading. */
    private fun lead(parent: Node, at: Int) {
        var node = checkNotNull(if (at == 1) parent.firstChild else parent.firstChild?.next)
        val open = levelAt(at)
        val item = if (open.kind == LevelKind.QUOTE) node else checkNotNull(node.firstChild)
        level = open
        frame = if (at == depth) from.frame else Frame.NONE
        settledLevel = level
        settledFrame = frame
        if (at < depth) lead(item, at + 1) else children(item, open)
        val outer = from.frame.prefix(at - 1)
        if (open.kind != LevelKind.QUOTE) {
            leave(open.parent, outer)
            restOfList(node as ListBlock, item.next, open.parent, open.number)
        }
        leave(open.parent, outer)
        node = node.next ?: return
        siblings(node, open.parent)
    }

    private fun levelAt(at: Int): Level {
        var level = checkNotNull(from.level)
        while (level.depth > at) level = checkNotNull(level.parent)
        return level
    }

    private fun leave(outer: Level?, outerFrame: Frame) {
        level = outer
        frame = outerFrame
        settledLevel = outer
        settledFrame = outerFrame
    }

    /** What is in the innermost of them, which is where the text goes on. */
    private fun children(parent: Node, inside: Level?) {
        var node = parent.firstChild
        if (inside != null) node = node?.next
        if (node is OrderedList && from.listNumber >= 0) {
            level = inside
            list(node, inside, from.listNumber, continues = true)
            node = node.next
        } else if (node != null && from.leaf != null) {
            leaves.resumed(node, from.leaf)
            node = node.next
        }
        siblings(node, inside)
    }

    private fun siblings(first: Node?, inside: Level?) {
        var node = first
        while (node != null) {
            level = inside
            block(node, inside)
            node = node.next
        }
    }

    private fun block(node: Node, inside: Level?) {
        when (node) {
            is BlockQuote -> container(node, Level(inside, LevelKind.QUOTE, '>', 0, 0, -1), -1)
            is OrderedList -> list(node, inside, node.markerStartNumber?.toLong() ?: 1, continues = false)
            is BulletList -> list(node, inside, -1, continues = false)
            is ParagraphNode, is HeadingNode, is ThematicBreak, is HtmlBlock, is FencedCodeBlock, is IndentedCodeBlock, is TableBlock ->
                leaves.leaf(node)
            is LinkReferenceDefinition -> {
                definitions += node
                definitionOffsets += source.lineStart(node)
            }
            else -> Unit
        }
    }

    private fun list(list: ListBlock, inside: Level?, start: Long, continues: Boolean) {
        val first = list.firstChild ?: return
        item(first, list, inside, start, continues)
        restOfList(list, first.next, inside, start)
    }

    /** [start] is the number of the item before [first]. */
    private fun restOfList(list: ListBlock, first: Node?, inside: Level?, start: Long) {
        var node = first
        var number = start
        while (node != null) {
            if (number >= 0) number++
            item(node, list, inside, number, continues = true)
            node = node.next
        }
    }

    private fun item(node: Node, list: ListBlock, inside: Level?, number: Long, continues: Boolean) {
        if (node !is ListItem) return
        val task = node.firstChild as? TaskListItemMarker
        val kind = when {
            task != null -> if (task.isChecked) LevelKind.TASK_DONE else LevelKind.TASK_OPEN
            list is OrderedList -> LevelKind.ORDERED
            else -> LevelKind.BULLET
        }
        val marker = if (list is OrderedList) list.markerDelimiter[0] else (list as BulletList).marker[0]
        container(node, Level(inside, kind, marker, node.markerIndent, node.contentIndent, number), if (continues) number else -1)
    }

    private fun container(node: Node, open: Level, listNumber: Long) {
        val outerLevel = open.parent
        val outerFrame = frame.continued()
        val before = blocks.size
        if (opening < 0) {
            opening = source.lineStart(node)
            openingNumber = listNumber
        }
        level = open
        frame = frame.inside(open.kind, open.number)
        siblings(node.firstChild, open)
        level = open
        // An empty item or quote is drawn too.
        if (blocks.size == before) leaves.empty(source.lineStart(node))
        leave(outerLevel, outerFrame)
    }

    // What the leaves need.

    /** The line that the next leaf's key and restart are at. */
    fun start(line: Int): Int = if (opening >= 0) opening else line

    fun frame(): Frame = frame

    /** The next parse may start at [line], where this leaf begins. [ready]: nothing after it can change that. */
    fun candidate(line: Int, ready: Boolean) {
        if (!ready || line >= source.unfinished || line <= from.offset || (settledLevel?.depth ?: 0) > Restart.MAX_DEPTH) return
        restart = Restart(line, settledLevel, settledFrame, if (opening >= 0) openingNumber else -1, null)
        restartBlock = blocks.size
    }

    /** The same inside a leaf, between two chunks. */
    fun candidateInside(line: Int, leaf: OpenLeaf) {
        if (line >= source.unfinished || line <= from.offset || (level?.depth ?: 0) > Restart.MAX_DEPTH) return
        restart = Restart(line, level, frame, -1, leaf)
        restartBlock = blocks.size
    }

    fun emit(block: Block) {
        blocks += block
        opening = -1
        openingNumber = -1
        frame = frame.continued()
        settledLevel = level
        settledFrame = frame
    }
}

internal class IntArrayList {
    private var items = IntArray(4)
    var size = 0
        private set

    operator fun get(at: Int): Int = items[at]

    operator fun plusAssign(item: Int) {
        if (size == items.size) items = items.copyOf(size * 2)
        items[size++] = item
    }
}
