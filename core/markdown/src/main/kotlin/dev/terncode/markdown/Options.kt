package dev.terncode.markdown

/** Skill names (without the currency sign) and model sources (`model:instance/slug`) that may appear in plain text. */
class Mentions(skills: Collection<String> = emptyList(), models: Collection<String> = emptyList()) {
    // The longest first, as the official client's expression tries them.
    internal val skills: List<String> = skills.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    internal val models: List<String> = models.filter { it.isNotEmpty() }.distinct().sortedByDescending { it.length }
    internal val isEmpty: Boolean get() = skills.isEmpty() && models.isEmpty()

    companion object {
        val NONE = Mentions()
    }
}

/**
 * [softBreaks]: a line break in the source is one on the screen. The official client does that for the user's
 * messages and not for the agent's. [math]: `$$` paragraphs and `math` fences are [CodeKind.MATH]. [html]: links, line
 * breaks and pictures written in HTML are what they say, and no other tag is shown; without it tags stay as they were written.
 */
class MarkdownOptions internal constructor(
    val softBreaks: Boolean,
    val math: Boolean,
    val mentions: Mentions,
    internal val gfm: Boolean,
    internal val ownImages: Boolean,
    val html: Boolean = false,
) {
    constructor(softBreaks: Boolean = false, math: Boolean = true, mentions: Mentions = Mentions.NONE, html: Boolean = false) :
        this(softBreaks, math, mentions, gfm = true, ownImages = true, html = html)
}

/** What a hostile message can cost at most. Beyond each limit the text is kept, as plain text. */
object Limits {
    const val CHUNK_LINES = 40

    /** UTF-16 units in a message. Above it nothing is parsed. */
    const val MESSAGE = 2 shl 20

    /** Text that is not parsed is cut into pieces of at most this many units (and [CHUNK_LINES] lines). */
    const val PLAIN_PIECE = 4096

    /** Open quotes, lists and items inside each other; a list counts twice (the list and its item). */
    const val BLOCK_DEPTH = 64

    /** Emphasis, links and so on inside each other. */
    const val INLINE_DEPTH = 32

    /** Units in one paragraph, heading or cell that is still looked through for emphasis and links. */
    const val INLINE_LENGTH = 20_000

    /** Characters in it that can open or close something. */
    const val INLINE_MARKS = 2_000

    const val TABLE_COLUMNS = 128

    /** Rows times columns. What follows is an ordinary paragraph. */
    const val TABLE_CELLS = 20_000

    /** Lines of a diagram or formula. A longer one is plain code. */
    const val DRAWN_LINES = 400

    /** Units in a line of code that still gets colours. */
    const val HIGHLIGHT_LINE = 4096
}
