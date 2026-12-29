package dev.terncode.markdown

/** Style bits of a run. */
object Style {
    const val STRONG = 1
    const val EMPHASIS = 2
    const val STRIKE = 4
    const val CODE = 8

    /** A web, mail or file link. The target says where to. */
    const val LINK = 16

    /** Something of T3's own: a context chip, a thread, a citation, a skill or a model. */
    const val MENTION = 32

    /** A picture inside a line. The text is its description, U+FFFC when it has none. */
    const val IMAGE = 64

    /** An HTML tag, as it was written. */
    const val HTML = 128
}

enum class TargetKind { LINK, IMAGE, CONTEXT, THREAD, CITATION, SKILL, MODEL }

/**
 * Where a run leads. [href] is as written in the message, untrusted: the user interface decides what may be opened.
 * [link] is the link around a picture.
 */
class Target(val kind: TargetKind, val href: String, val title: String?, val link: Target? = null) {
    override fun equals(other: Any?) = this === other ||
        (other is Target && kind == other.kind && href == other.href && title == other.title && link == other.link)

    override fun hashCode() = href.hashCode()
    override fun toString() = "$kind:$href"
}

/**
 * Text and its runs. The runs cover the text from 0 to its end without holes, so each can be handed to
 * `drawTextRun`: three numbers per run, its end, its [Style] bits and the index of its [Target] (-1 for none).
 * Neighbouring runs always differ. Line breaks in [text] are `\n`.
 */
class RichText internal constructor(val text: String, private val runs: IntArray, private val targets: Array<Target>) {
    val runCount: Int get() = runs.size / STRIDE
    fun start(run: Int): Int = if (run == 0) 0 else runs[(run - 1) * STRIDE]
    fun end(run: Int): Int = runs[run * STRIDE]
    fun style(run: Int): Int = runs[run * STRIDE + 1]
    fun target(run: Int): Target? = runs[run * STRIDE + 2].let { if (it < 0) null else targets[it] }

    override fun equals(other: Any?) = this === other ||
        (other is RichText && text == other.text && runs.contentEquals(other.runs) && targets.contentEquals(other.targets))

    override fun hashCode() = text.hashCode()
    override fun toString() = text

    companion object {
        internal const val STRIDE = 3
        internal val NO_TARGETS = emptyArray<Target>()
        val EMPTY = RichText("", IntArray(0), NO_TARGETS)
        fun plain(text: String): RichText = if (text.isEmpty()) EMPTY else RichText(text, intArrayOf(text.length, 0, -1), NO_TARGETS)
    }
}
