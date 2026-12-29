package dev.terncode.markdown

import org.commonmark.node.DefinitionMap
import org.commonmark.node.LinkReferenceDefinition

/**
 * The blocks of a message at one moment. Immutable, and cheap to make: the blocks that are done are shared with the
 * lists before and after it.
 *
 * [doneCount] blocks at the start were not parsed again; [firstChanged] is the first index at which this list differs
 * from the one before it (its size when it does not). [isPlain]: too long to parse, see [Limits.MESSAGE].
 */
class MarkdownBlocks internal constructor(
    private val done: Array<Block?>,
    val doneCount: Int,
    private val tail: List<Block>,
    val firstChanged: Int,
    val isPlain: Boolean,
) : AbstractList<Block>(), RandomAccess {
    override val size: Int get() = doneCount + tail.size

    override fun get(index: Int): Block {
        if (index >= doneCount) return tail[index - doneCount]
        return checkNotNull(done[index])
    }
}

object Markdown {
    /** The whole message in one parse. Any thread. */
    fun parse(text: String, options: MarkdownOptions = MarkdownOptions()): MarkdownBlocks {
        val blocks = if (text.length > Limits.MESSAGE) null else orNull { Pass(text, Restart.begin(text), options, Inlines(options)).run(Engine(options.gfm)).blocks }
        if (blocks != null) return MarkdownBlocks(arrayOfNulls(0), 0, blocks, 0, isPlain = false)
        val plain = ArrayList<Block>()
        Plain.split(text, 0, plain)
        return MarkdownBlocks(arrayOfNulls(0), 0, plain, 0, isPlain = true)
    }

    /** For tests: what is done with an error instead of showing the message as plain text. */
    @Volatile internal var onError: (Throwable) -> Unit = {}

    /** A message that the library fails on is shown as plain text: it must not take the thread it is in with it. */
    internal inline fun <T : Any> orNull(work: () -> T): T? = try {
        work()
    } catch (error: RuntimeException) {
        onError(error)
        null
    } catch (error: StackOverflowError) {
        onError(error)
        null
    }
}

/**
 * A message that is being written. Each [update] parses only from the last point that later text cannot change; the
 * blocks before it keep their identity. The result always equals [Markdown.parse] of the same text. One thread at a
 * time; the lists it returns may be read from any thread.
 *
 * Text that does not continue the text before is parsed as a whole. A link definition that arrives after a block that
 * uses its label makes the parse start at that block (and so does each change to it while it is still the last line).
 */
class MarkdownStream(private val options: MarkdownOptions = MarkdownOptions()) {
    /** Blocks from [restart] on whose text looks up [labels], with the definitions it found, if any, after itself. */
    private class OpenLabels(val restart: Restart, val count: Int, val labels: HashMap<String, LinkReferenceDefinition?>)

    private class Definition(val offset: Int, val node: LinkReferenceDefinition)

    private val engine = Engine(options.gfm)
    private val inlines = Inlines(options)
    private var text = ""
    private var restart: Restart? = null
    private var done = arrayOfNulls<Block>(INITIAL)
    private var doneCount = 0
    private val open = ArrayList<OpenLabels>()

    /** A block that is done uses a definition that is not. */
    private var anyUsed = false
    private val definitions = ArrayList<Definition>()
    private var plainFrom = -1

    var blocks: MarkdownBlocks = MarkdownBlocks(arrayOfNulls(0), 0, emptyList(), 0, isPlain = false)
        private set

    /** [same]: how many characters at the start the caller knows to be those of the last text; saves comparing them. */
    fun update(next: String, same: Int = 0): MarkdownBlocks {
        val length = text.length
        val continues = next.length >= length && (same >= length || next.startsWith(text))
        if (continues && next.length == length && restart != null) return blocks
        if (!continues) reset()
        text = next
        val before = blocks
        blocks = if (plainFrom >= 0 || next.length > Limits.MESSAGE) plain(before) else parsed(before)
        return blocks
    }

    private fun reset() {
        restart = null
        done = arrayOfNulls(INITIAL)
        doneCount = 0
        open.clear()
        anyUsed = false
        definitions.clear()
        engine.forget()
        plainFrom = -1
    }

    private fun parsed(before: MarkdownBlocks): MarkdownBlocks = Markdown.orNull {
        var pass = pass()
        while (true) {
            rewind(outdated(pass) ?: break)
            pass = pass()
        }
        commit(pass, before)
    } ?: plain(before)

    private fun pass(): Pass {
        val from = restart?.takeIf { doneCount > 0 || it.offset > 1 } ?: Restart.begin(text)
        restart = from
        return Pass(text, from, options, inlines).run(engine)
    }

    /** The first blocks that were made with other definitions than [pass] has found. */
    private fun outdated(pass: Pass): OpenLabels? {
        if (open.isEmpty() || (pass.definitions.isEmpty() && !anyUsed)) return null
        val found = found(pass)
        return open.firstOrNull { use -> use.labels.any { (label, used) -> !same(used, found[label]) } }
    }

    private fun found(pass: Pass): DefinitionMap<LinkReferenceDefinition> {
        val found = DefinitionMap(LinkReferenceDefinition::class.java)
        for (definition in pass.definitions) found.putIfAbsent(definition.label, definition)
        return found
    }

    private fun same(one: LinkReferenceDefinition?, other: LinkReferenceDefinition?): Boolean =
        one === other || (one != null && other != null && one.destination == other.destination && one.title == other.title)

    private fun rewind(to: OpenLabels) {
        // Lists that were handed out share the array.
        done = done.copyOf(maxOf(to.count, INITIAL)).also { it.fill(null, to.count) }
        doneCount = to.count
        restart = to.restart
        while (open.size > 0 && open.last().count >= to.count) open.removeAt(open.size - 1)
        definitions.removeAll { it.offset >= to.restart.offset }
        engine.forget()
        for (definition in definitions) engine.define(definition.node)
    }

    private fun commit(pass: Pass, before: MarkdownBlocks): MarkdownBlocks {
        val start = doneCount
        val firstChanged = keepIdentity(pass.blocks, start, before)
        val next = pass.restart ?: return MarkdownBlocks(done, doneCount, pass.blocks, firstChanged, isPlain = false)
        val count = pass.restartBlock
        append(pass.blocks, count)
        remember(pass, next)
        restart = next
        return MarkdownBlocks(done, doneCount, ArrayList(pass.blocks.subList(count, pass.blocks.size)), firstChanged, isPlain = false)
    }

    /** Puts the old object where the new one is equal, and returns the first index where it is not. */
    private fun keepIdentity(blocks: ArrayList<Block>, start: Int, before: MarkdownBlocks): Int {
        var firstChanged = -1
        for (at in blocks.indices) {
            val old = if (start + at < before.size) before[start + at] else null
            if (old != null && old == blocks[at]) blocks[at] = old else if (firstChanged < 0) firstChanged = start + at
        }
        return if (firstChanged < 0) start + blocks.size else firstChanged
    }

    private fun append(blocks: List<Block>, count: Int) {
        if (doneCount + count > done.size) done = done.copyOf(maxOf(done.size * 2, doneCount + count))
        // Lists that were handed out end before these places.
        for (at in 0 until count) done[doneCount + at] = blocks[at]
        doneCount += count
    }

    private fun remember(pass: Pass, next: Restart) {
        if (engine.openLabels.isNotEmpty()) {
            val found = found(pass)
            val labels = HashMap<String, LinkReferenceDefinition?>()
            for (label in engine.openLabels) labels[label] = found[label].also { if (it != null) anyUsed = true }
            open += OpenLabels(checkNotNull(restart), doneCount - pass.restartBlock, labels)
        }
        var defined = false
        for ((at, node) in pass.definitions.withIndex()) {
            if (pass.definitionOffsets[at] >= next.offset) break
            engine.define(node)
            definitions += Definition(pass.definitionOffsets[at], node)
            defined = true
        }
        if (defined) settle()
    }

    /** Labels that are now defined before everything that can still come. */
    private fun settle() {
        for (use in open) use.labels.keys.removeIf(engine::isDefined)
        open.removeIf { it.labels.isEmpty() }
        anyUsed = open.any { use -> use.labels.values.any { it != null } }
    }

    private fun plain(before: MarkdownBlocks): MarkdownBlocks {
        if (plainFrom < 0) {
            reset()
            plainFrom = 0
        }
        val pieces = ArrayList<Block>()
        plainFrom = Plain.split(text, plainFrom, pieces)
        val start = doneCount
        val firstChanged = keepIdentity(pieces, start, before)
        append(pieces, pieces.size - 1)
        return MarkdownBlocks(done, doneCount, listOf(pieces.last()), firstChanged, isPlain = true)
    }

    private companion object {
        const val INITIAL = 16
    }
}

/** Text that is not parsed, in pieces that the list can show one by one. */
internal object Plain {
    /** Adds the pieces from [from] on (at least one) and returns where the last of them begins. */
    fun split(text: String, from: Int, out: MutableList<Block>): Int {
        var at = from
        while (true) {
            val end = end(text, at)
            out += Paragraph(Leaves.key(at), Frame.NONE, false, RichText.plain(text.substring(at, end).trimEnd('\n', '\r')))
            // The last piece may still grow.
            if (end >= text.length) return at
            at = end
        }
    }

    private fun end(text: String, from: Int): Int {
        var lines = 0
        var at = from
        while (at < text.length && at - from < Limits.PLAIN_PIECE) {
            if (text[at++] == '\n' && ++lines == Limits.CHUNK_LINES) return at
        }
        if (at >= text.length) return text.length
        val splitsPair = text[at - 1].isHighSurrogate() && text[at].isLowSurrogate()
        val splitsLineEnd = text[at - 1] == '\r' && text[at] == '\n'
        return if (splitsPair || splitsLineEnd) at + 1 else at
    }
}
