package dev.terncode.markdown

/**
 * One lazy item of a message. Immutable.
 *
 * [key] is unique inside a message and stays the same while text is appended to it. [frame] says which quotes and
 * list items the block is in. [gap]: an empty line comes before it in the source (loose or tight lists, for spacing).
 */
sealed class Block(val key: Long, val frame: Frame, val gap: Boolean) {
    internal abstract fun sameContent(other: Block): Boolean

    /** Equal in everything that is drawn and in the key. */
    final override fun equals(other: Any?): Boolean = this === other ||
        (other is Block && javaClass === other.javaClass && key == other.key && gap == other.gap && frame == other.frame && sameContent(other))

    final override fun hashCode(): Int = key.hashCode()
    override fun toString(): String = "${javaClass.simpleName}@$key"
}

class Paragraph(key: Long, frame: Frame, gap: Boolean, val text: RichText) : Block(key, frame, gap) {
    override fun sameContent(other: Block) = other is Paragraph && text == other.text
}

class Heading(key: Long, frame: Frame, gap: Boolean, val level: Int, val text: RichText) : Block(key, frame, gap) {
    override fun sameContent(other: Block) = other is Heading && level == other.level && text == other.text
}

class Rule(key: Long, frame: Frame, gap: Boolean) : Block(key, frame, gap) {
    override fun sameContent(other: Block) = true
}

/** A picture on its own: alone on its line, or after the last word of its paragraph. */
class ImageBlock(key: Long, frame: Frame, gap: Boolean, val target: Target, val alt: String) : Block(key, frame, gap) {
    override fun sameContent(other: Block) = other is ImageBlock && target == other.target && alt == other.alt
}

/** Block HTML, as the text that was written. Nothing in it is interpreted. */
class HtmlText(key: Long, frame: Frame, gap: Boolean, val text: String) : Block(key, frame, gap) {
    override fun sameContent(other: Block) = other is HtmlText && text == other.text
}

enum class CodeKind { CODE, MERMAID, MATH }

/**
 * Up to [Limits.CHUNK_LINES] lines of a fence, an indented code block or a formula. A diagram or a formula is never
 * cut. [text] has no line break at its end; lines in it end with `\n`.
 */
class CodeChunk(
    key: Long,
    frame: Frame,
    gap: Boolean,
    val fence: Fence,
    val text: String,
    val part: Part,
) : Block(key, frame, gap) {
    override fun sameContent(other: Block) = other is CodeChunk && fence == other.fence && text == other.text && part == other.part
}

/**
 * What the chunks of one code block share. [group] is the key of its first chunk, for shared horizontal scrolling.
 * [language] is the first word of [info] in lower case, empty when there is none.
 */
class Fence(val group: Long, val kind: CodeKind, val info: String) {
    val language: String = languageOf(info)

    override fun equals(other: Any?) = this === other || (other is Fence && group == other.group && kind == other.kind && info == other.info)
    override fun hashCode() = group.hashCode()

    internal companion object {
        fun languageOf(info: String): String {
            var to = 0
            while (to < info.length && info[to] > ' ' && info[to] != '{' && info[to] != ',') to++
            return info.substring(0, to).lowercase()
        }
    }
}

/**
 * Where a chunk stands in its code block or table: [index] from 0, [lines] or rows in it, [widest] line in UTF-16
 * units (tabs count as one; 0 for tables). [complete]: the block has ended, only ever set on the last chunk.
 */
data class Part(val index: Int, val lines: Int, val widest: Int, val last: Boolean, val complete: Boolean) {
    val first: Boolean get() = index == 0
}

enum class Align { NONE, LEFT, CENTER, RIGHT }

/** Up to [Limits.CHUNK_LINES] rows of a table. Every chunk carries the header, so each can be laid out on its own. */
class TableChunk(
    key: Long,
    frame: Frame,
    gap: Boolean,
    val group: Long,
    val head: TableHead,
    val rows: List<TableRow>,
    val part: Part,
) : Block(key, frame, gap) {
    override fun sameContent(other: Block) =
        other is TableChunk && group == other.group && part == other.part && head == other.head && rows == other.rows
}

class TableHead(val aligns: List<Align>, val cells: TableRow) {
    val columns: Int get() = aligns.size
    override fun equals(other: Any?) = this === other || (other is TableHead && aligns == other.aligns && cells == other.cells)
    override fun hashCode() = cells.hashCode()
}

class TableRow internal constructor(private val cells: Array<RichText>) {
    val size: Int get() = cells.size
    operator fun get(column: Int): RichText = if (column < cells.size) cells[column] else RichText.EMPTY
    override fun equals(other: Any?) = this === other || (other is TableRow && cells.contentEquals(other.cells))
    override fun hashCode() = cells.contentHashCode()
}
