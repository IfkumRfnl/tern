package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.markdown.Block
import dev.terncode.markdown.CodeChunk
import dev.terncode.markdown.Heading
import dev.terncode.markdown.HtmlText
import dev.terncode.markdown.ImageBlock
import dev.terncode.markdown.LevelKind
import dev.terncode.markdown.Markdown
import dev.terncode.markdown.MarkdownOptions
import dev.terncode.markdown.MarkdownStream
import dev.terncode.markdown.Paragraph
import dev.terncode.markdown.Rule
import dev.terncode.markdown.TableChunk
import dev.terncode.markdown.TableRow

/** Room above a block, in dp: the `gap`, `padding` and `margin` of `.md` and what is in it. */
internal object Gaps {
    const val BLOCK = 12f
    const val ITEM = 3f
    const val LOOSE_ITEM = 8f
    const val SAME_ITEM = 4f
    const val HEADING = 8f

    /** `.b.code{margin-block:2px}` */
    const val CODE = 2f
}

/** The blocks of one message, with what is needed to make those of its next text without starting over. */
internal class Prose(val text: String, val blocks: List<RBlock>, private val source: List<Block>, private val from: IntArray, private val stream: MarkdownStream?, old: List<RBlock>? = null) {
    val isGrowing: Boolean get() = stream != null

    /** [blocks] with each `<details>` as a fold ([Details]): what the timeline shows. */
    val shown: List<RBlock> = if (Details.mayHold(text)) Details.group(blocks, old) else blocks

    /** [next] of the same message. Blocks that stay the same are the same objects. */
    fun next(key: String, next: String, streaming: Boolean): Prose {
        if (next == text && streaming == isGrowing) return this
        // The parser's own blocks are only needed to go on.
        if (next == text && !streaming) return Prose(text, blocks, emptyList(), from, null, shown)
        if (stream == null) return agent(key, next, streaming).keeping(blocks, shown)
        val parsed = stream.update(ProseText.prepared(CodexQuestions.blank(next)))
        val made = BlockMaker(key, parsed, CardPart.None).after(blocks, from, source, parsed.firstChanged)
        return Prose(next, made.blocks, if (streaming) parsed else emptyList(), made.from, if (streaming) stream else null, shown)
    }

    private fun keeping(old: List<RBlock>, oldShown: List<RBlock>): Prose =
        Prose(text, blocks.mapIndexed { i, b -> old.getOrNull(i)?.takeIf { it.looksLike(b) } ?: b }, source, from, stream, oldShown)

    companion object {
        private val AGENT = MarkdownOptions(html = true)
        private val USER = MarkdownOptions(softBreaks = true, html = true)

        fun agent(key: String, text: String, streaming: Boolean): Prose {
            if (!streaming) return parse(key, text, AGENT)
            val stream = MarkdownStream(AGENT)
            val parsed = stream.update(ProseText.prepared(CodexQuestions.blank(text)))
            val made = BlockMaker(key, parsed, CardPart.None).all()
            return Prose(text, made.blocks, parsed, made.from, stream)
        }

        private fun parse(key: String, text: String, options: MarkdownOptions): Prose {
            val made = BlockMaker(key, Markdown.parse(ProseText.prepared(CodexQuestions.blank(text)), options), CardPart.None).all()
            // Finished: the parser's own blocks are not needed again.
            return Prose(text, made.blocks, emptyList(), made.from, null)
        }

        /**
         * The card of the user's message. A long one shows its beginning and a line that shows the rest, as T3 folds what
         * is higher than about fourteen lines; [open] is all of it with the line that folds it again. Behind a [head] that is a
         * [SenderBlock] there is nothing until it is open, and that line is what folds it.
         */
        fun user(key: String, written: String, attachments: List<AttachmentMark>, open: Boolean = false, head: RBlock? = null): List<RBlock> {
            val folds = head is SenderBlock
            if (head is SenderBlock && !open) return listOf(head.placed(card = CardPart.Only))
            val text = AssistantQuotes.shown(written)
            val long = !folds && text.isNotBlank() && LongText.isLong(text)
            val shown = if (long && !open) LongText.beginning(text) else text
            val top = listOfNotNull(head)
            val files = if (attachments.isEmpty()) emptyList() else listOf(AttachmentsBlock(BlockKey(key, BlockKey.ATTACHMENTS), if (top.isEmpty() || folds) 0f else Gaps.ITEM, attachments, CardPart.None))
            val words = if (shown.isBlank()) emptyList() else BlockMaker(key, Markdown.parse(ProseText.prepared(SecretRefs.linked(shown)), USER), CardPart.None, if (folds) files.size else top.size + files.size).all().blocks
                .let { if (Details.mayHold(shown)) Details.group(it) else it }
            val more = if (long) listOf(MoreBlock(BlockKey(key, BlockKey.MORE), 0f, open, CardPart.None)) else emptyList()
            val all = top + files + words + more
            return all.mapIndexed { i, b -> b.placed(card = CardPart.of(i, all.size)) }
        }
    }
}

/** Parsed blocks as the items of the timeline. The chunks of one fence become one item. */
internal class BlockMaker(private val entry: String, private val source: List<Block>, private val card: CardPart, private val before: Int = 0) {
    class Made(val blocks: List<RBlock>, val from: IntArray)

    private val out = ArrayList<RBlock>(source.size)
    private var from = IntArray(source.size)

    fun all(): Made {
        make(0)
        return Made(out, from.copyOf(out.size))
    }

    /** Takes over what was made of the first [same] blocks of the source. */
    fun after(old: List<RBlock>, oldFrom: IntArray, oldSource: List<Block>, same: Int): Made {
        var keep = 0
        while (keep < old.size && endOf(oldFrom, keep, oldSource.size) <= same) keep++
        for (i in 0 until keep) {
            from[i] = oldFrom[i]
            out += old[i]
        }
        make(if (keep == old.size) oldSource.size.coerceAtMost(source.size) else oldFrom[keep])
        return Made(out, from.copyOf(out.size))
    }

    private fun endOf(starts: IntArray, i: Int, size: Int) = if (i + 1 < starts.size) starts[i + 1] else size

    /** A chunk that gets another one behind it is no longer the last: it has changed itself, and what was made of it goes with it. */
    private fun isContinued(a: Block?, b: Block) = a is CodeChunk && b is CodeChunk && a.fence.group == b.fence.group

    private fun make(start: Int) {
        var at = start
        while (at < source.size) {
            var end = at + 1
            while (end < source.size && isContinued(source[end - 1], source[end])) end++
            if (out.size == from.size) from = from.copyOf(from.size * 2 + 1)
            from[out.size] = at
            out += block(at, end)
            at = end
        }
    }

    private fun block(at: Int, end: Int): RBlock {
        val b = source[at]
        val key = BlockKey(entry, b.key)
        val top = top(at)
        val nest = if (at > 0 && source[at - 1].frame === b.frame) nestOf(at) else inAlerts(Nest.of(b.frame))
        return when (b) {
            is Paragraph -> alert(key, top, b, nest) ?: TextBlock(key, top, TextRole.Body, RText.of(b.text), nest, card)
            is Heading -> TextBlock(key, top, TextRole.Heading, RText.of(b.text), nest, card, b.level)
            is HtmlText -> TextBlock(key, top, TextRole.Html, RText.plain(b.text), nest, card)
            is Rule -> RuleBlock(key, top, nest, card)
            is ImageBlock -> PictureBlock(key, top, b.target, b.alt, nest, card)
            is TableChunk -> table(key, top, at, b, nest)
            is CodeChunk -> code(key, top, at, end, nest)
        }
    }

    /** Blocks of one item share their frame and then their nest. */
    private fun nestOf(at: Int): Nest = out.lastOrNull()?.nest ?: Nest.of(source[at].frame)

    /** The title of an alert, which makes one of the quote it opens. */
    private fun alert(key: BlockKey, top: Float, b: Paragraph, nest: Nest): RBlock? {
        val words = b.text.text
        if (words.length < 2 || words[0] != ProseText.ALERT_MARK || nest.depth == 0) return null
        val alert = Alert.entries.firstOrNull { words.startsWith(it.name, 1) } ?: return null
        return TextBlock(key, top, TextRole.Alert, RText.plain(alert.name), nest.with(nest.depth - 1, alert), card)
    }

    /** A quote that goes on is the alert it was for the block before. */
    private fun inAlerts(nest: Nest): Nest {
        val before = out.lastOrNull()?.nest ?: return nest
        var made = nest
        for (level in 0 until minOf(nest.depth, before.depth)) {
            if (nest.opens(level)) break
            before.alert(level)?.let { made = made.with(level, it) }
        }
        return made
    }

    private fun top(at: Int): Float {
        val b = source[at]
        val gap = when {
            at > 0 -> between(source[at - 1], b)
            before > 0 -> Gaps.BLOCK
            else -> 0f
        }
        return gap + (if (b is Heading) Gaps.HEADING else 0f) + (if (b is CodeChunk) Gaps.CODE else 0f)
    }

    private fun between(a: Block, b: Block): Float {
        if (b is TableChunk && !b.part.first) return 0f
        val after = if (a is CodeChunk) Gaps.CODE else 0f
        if (a.frame.depth == 0 || b.frame.depth == 0) return Gaps.BLOCK + after
        if ((out.lastOrNull() as? TextBlock)?.role == TextRole.Alert) return Gaps.SAME_ITEM
        // Two quotes, one after the other, are two things.
        if (b.frame.opens(0) && b.frame.kind(0) == LevelKind.QUOTE) return Gaps.BLOCK + after
        if ((0 until b.frame.depth).any { b.frame.opens(it) }) return after + if (b.gap) Gaps.LOOSE_ITEM else Gaps.ITEM
        return after + if (b.gap) Gaps.LOOSE_ITEM else Gaps.SAME_ITEM
    }

    private fun code(key: BlockKey, top: Float, at: Int, end: Int, nest: Nest): RBlock {
        val first = source[at] as CodeChunk
        val last = source[end - 1] as CodeChunk
        val chunks = (at until end).map { (source[it] as CodeChunk).text }
        var lines = 0
        for (i in at until end) lines += (source[i] as CodeChunk).part.lines
        return CodeBlock(key, top, infoOf(first), maxOf(lines, 1), CodeText(chunks), nest, last.part.complete, card)
    }

    private fun table(key: BlockKey, top: Float, at: Int, b: TableChunk, nest: Nest): RBlock {
        val columns = b.head.columns
        val rows = b.rows.map { cells(it, columns) }
        val ends = CardPart.of(b.part.index, if (b.part.last) b.part.index + 1 else Int.MAX_VALUE)
        return TableBlock(key, top, b.head.aligns, cells(b.head.cells, columns), rows, sample(at, b, rows, columns), ends, nest)
    }

    /** The first pieces of the table, for widths that all of its pieces agree on. */
    private fun sample(at: Int, b: TableChunk, rows: List<List<RText>>, columns: Int): List<List<RText>> {
        if (b.part.first) return rows
        (out.lastOrNull() as? TableBlock)?.let { return it.sample }
        var first = at
        while (first > 0 && (source[first] as? TableChunk)?.part?.first == false) first--
        return (source[first] as? TableChunk)?.rows?.map { cells(it, columns) } ?: rows
    }

    private fun cells(row: TableRow, columns: Int) = List(columns) { RText.of(row[it]) }

    companion object {
        /** More lines than this cannot stand in the timeline at any text size. */
        const val CODE_HEAD = 18

        internal fun firstLines(text: String, count: Int): String {
            var at = -1
            repeat(count) {
                at = text.indexOf('\n', at + 1)
                if (at < 0) return text
            }
            return text.substring(0, at)
        }

        private val PATH = Regex("""(?:^|\s)path=(\S+)""")

        internal fun infoOf(chunk: CodeChunk): CodeInfo {
            val fence = chunk.fence
            val path = PATH.find(fence.info)?.groupValues?.get(1).orEmpty()
            val info = CodeInfo(fence.kind, fence.language, fence.info.substringBefore(' '), path)
            return if (path.isEmpty() && info.isDiff) info.copy(path = fileOf(chunk.text)) else info
        }

        /** The one file a patch says it changes; nothing when it names none, or several. */
        internal fun fileOf(patch: String): String {
            val names = FILES.findAll(patch).map { m -> m.groupValues[2].takeIf { it != "/dev/null" } ?: m.groupValues[1] }.distinct().take(2).toList()
            return names.singleOrNull()?.takeIf { it != "/dev/null" }.orEmpty()
        }

        private val FILES = Regex("""^--- (?:a/)?(\S+)[^\n]*\n\+\+\+ (?:b/)?(\S+)""", RegexOption.MULTILINE)
    }
}
