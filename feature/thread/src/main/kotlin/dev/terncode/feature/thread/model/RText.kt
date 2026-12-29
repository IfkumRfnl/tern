package dev.terncode.feature.thread.model

import dev.terncode.markdown.Frame
import dev.terncode.markdown.LevelKind
import dev.terncode.markdown.RichText
import dev.terncode.markdown.Style
import dev.terncode.markdown.Target

/**
 * Text and its runs, as [RichText], in a form that this module can write to the tail and read back. Three numbers per run:
 * its end, its style bits ([dev.terncode.markdown.Style]) and the index of its target or -1.
 */
class RText(val text: String, internal val runs: IntArray, internal val targets: Array<Target>) {
    val runCount: Int get() = runs.size / STRIDE

    fun start(run: Int): Int = if (run == 0) 0 else runs[(run - 1) * STRIDE]
    fun end(run: Int): Int = runs[run * STRIDE]
    fun style(run: Int): Int = runs[run * STRIDE + 1]
    fun target(run: Int): Target? = runs[run * STRIDE + 2].let { if (it < 0) null else targets[it] }

    override fun equals(other: Any?) = this === other ||
        (other is RText && text == other.text && runs.contentEquals(other.runs) && targets.contentEquals(other.targets))

    override fun hashCode() = text.hashCode()
    override fun toString() = text

    companion object {
        internal const val STRIDE = 3
        internal val NO_TARGETS = emptyArray<Target>()
        val EMPTY = RText("", IntArray(0), NO_TARGETS)

        fun plain(text: String): RText = if (text.isEmpty()) EMPTY else RText(text, intArrayOf(text.length, 0, -1), NO_TARGETS)

        /** Words of a provider or a tool: what stands between backticks is code, nothing else is read into them. */
        fun withCode(text: String): RText {
            if ('`' !in text) return plain(text)
            val out = RTextBuilder()
            var at = 0
            for (m in CODE.findAll(text)) {
                out.add(text.substring(at, m.range.first)).add(m.groupValues[1], Style.CODE)
                at = m.range.last + 1
            }
            return out.add(text.substring(at)).build()
        }

        private val CODE = Regex("`([^`\n]+)`")

        fun of(rich: RichText): RText {
            if (rich.text.isEmpty()) return EMPTY
            val runs = IntArray(rich.runCount * STRIDE)
            var targets: ArrayList<Target>? = null
            for (run in 0 until rich.runCount) {
                runs[run * STRIDE] = rich.end(run)
                runs[run * STRIDE + 1] = rich.style(run)
                val target = rich.target(run)
                runs[run * STRIDE + 2] = if (target == null) -1 else {
                    val all = targets ?: ArrayList<Target>(2).also { targets = it }
                    // One link with a bold word in it is several runs with one target.
                    if (all.lastOrNull() !== target) all += target
                    all.size - 1
                }
            }
            return RText(rich.text, runs, targets?.toTypedArray() ?: NO_TARGETS)
        }
    }
}

/** Several texts with their own styles in one, for lines that this module words itself. */
class RTextBuilder {
    private val text = StringBuilder()
    private var runs = IntArray(0)

    fun add(words: String, style: Int = 0): RTextBuilder {
        if (words.isEmpty()) return this
        text.append(words)
        runs += intArrayOf(text.length, style, -1)
        return this
    }

    fun build(): RText = if (text.isEmpty()) RText.EMPTY else RText(text.toString(), runs, RText.NO_TARGETS)
}

/** What a quote is that begins with `[!NOTE]` (T3 `markdownGithubAlerts.ts`). */
enum class Alert { Note, Tip, Important, Warning, Caution }

/** The quotes and list items around a block, outermost first; packed as kind, opens and number per level. A quote that is an [Alert] has it for its number. */
class Nest(internal val levels: LongArray) {
    val depth: Int get() = levels.size
    fun kind(level: Int): LevelKind = KINDS[(levels[level] and KIND_MASK).toInt()]

    /** The block is the first of that item, where its marker is drawn. */
    fun opens(level: Int): Boolean = levels[level] and OPENS != 0L
    fun number(level: Int): Long = levels[level] shr NUMBER_SHIFT
    fun alert(level: Int): Alert? = if (kind(level) == LevelKind.QUOTE) Alert.entries.getOrNull(number(level).toInt() - 1) else null

    /** The same with the quote at [level] as an alert. */
    fun with(level: Int, alert: Alert): Nest =
        Nest(levels.copyOf().also { it[level] = ((alert.ordinal + 1L) shl NUMBER_SHIFT) or (it[level] and (OPENS or KIND_MASK)) })

    val opensAny: Boolean get() = levels.any { it and OPENS != 0L }
    val inList: Boolean get() = levels.any { (it and KIND_MASK).toInt() != LevelKind.QUOTE.ordinal }

    override fun equals(other: Any?) = this === other || (other is Nest && levels.contentEquals(other.levels))
    override fun hashCode() = levels.contentHashCode()

    companion object {
        private val KINDS = LevelKind.entries.toTypedArray()
        private const val KIND_MASK = 7L
        private const val OPENS = 8L
        private const val NUMBER_SHIFT = 8
        val NONE = Nest(LongArray(0))

        internal fun isReadable(levels: LongArray) = levels.all { it and KIND_MASK < KINDS.size }

        fun of(frame: Frame): Nest {
            if (frame.depth == 0) return NONE
            return Nest(
                LongArray(frame.depth) {
                    val opens = if (frame.opens(it)) OPENS else 0L
                    (frame.number(it) shl NUMBER_SHIFT) or opens or frame.kind(it).ordinal.toLong()
                },
            )
        }
    }
}
