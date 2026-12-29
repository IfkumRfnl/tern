// A `<details>` fold as T3 Code draws it in a message: apps/mobile/src/features/threads/ThreadFeed.tsx
// (`MarkdownDetailsFold`) and apps/mobile/src/lib/markdownDetails.ts (`splitMarkdownDetails`, the `open` attribute)
// at 2fe9f932 (MIT, see NOTICE). The fold's line is its summary after a chevron; what it holds is under it, indented.
package dev.terncode.feature.thread.model

/**
 * The line of a `<details>` fold. [body]: the blocks it holds, as the message made them; they stand after it in the list
 * only while it is [open]. [initially]: written `<details open>`.
 */
class DetailsBlock(
    key: BlockKey,
    top: Float,
    val label: RText,
    override val nest: Nest,
    val body: List<RBlock>,
    val open: Boolean,
    val initially: Boolean,
    card: CardPart = CardPart.None,
) : RBlock(key, top, card) {
    /** What is drawn: the summary, as a line of text in its place. */
    val head: TextBlock = TextBlock(key, top, TextRole.Fold, label, nest, card, level = if (open) 1 else 0)

    fun opened(open: Boolean): DetailsBlock = if (open == this.open) this else DetailsBlock(key, top, label, nest, body, open, initially, card)

    override fun copy(top: Float, card: CardPart) = DetailsBlock(key, top, label, nest, body, open, initially, card)
    override fun sameContent(other: RBlock) = other is DetailsBlock && open == other.open && initially == other.initially &&
        nest == other.nest && label == other.label && body.size == other.body.size && body.indices.all { body[it].looksLike(other.body[it]) }
}

internal object Details {
    /** How [ProseText] marks the summary of a fold, before it is parsed: closed, or written open. */
    const val CLOSED = '\uE000'
    const val OPEN = '\uE001'

    /** Whether a message's text may hold a fold, cheaply. */
    fun mayHold(text: String): Boolean = text.contains("<details", ignoreCase = true)

    /**
     * The blocks of a message with each fold as its line, the blocks it holds inside it; one written open stands open with
     * them after it. [old]: the blocks made of the text before, whose folds are kept when they look the same.
     */
    fun group(blocks: List<RBlock>, old: List<RBlock>? = null): List<RBlock> {
        if (blocks.none(::isHead)) return blocks
        val before = old?.filterIsInstance<DetailsBlock>()?.associateBy { it.key }.orEmpty()
        val out = ArrayList<RBlock>(blocks.size)
        var i = 0
        while (i < blocks.size) {
            val b = blocks[i]
            if (!isHead(b)) {
                out += b
                i++
                continue
            }
            val head = b as TextBlock
            val end = bodyEnd(blocks, i)
            val body = group(blocks.subList(i + 1, end), old)
            val open = head.text.text[0] == OPEN
            val made = DetailsBlock(head.key, head.top, label(head.text), head.nest, body, open, open, head.card)
            out += before[made.key]?.takeIf { it.looksLike(made) } ?: made
            if (open) out += body
            i = end
        }
        return out
    }

    /**
     * The blocks with the folds in [toggled] the other way than the message made them. Runs over the blocks as the
     * message made them, where a fold that is open has its body after it.
     */
    fun apply(blocks: List<RBlock>, toggled: Set<BlockKey>): List<RBlock> {
        val out = ArrayList<RBlock>(blocks.size + 8)
        var i = 0
        while (i < blocks.size) {
            val b = blocks[i++]
            if (b !is DetailsBlock || b.key !in toggled) {
                out += b
                continue
            }
            if (b.open) {
                out += b.opened(false)
                i += b.body.size
            } else {
                out += b.opened(true).placed(card = headCard(b.card))
                out += apply(carded(b.body, b.card), toggled)
            }
        }
        return out
    }

    private fun isHead(b: RBlock): Boolean = b is TextBlock && b.role == TextRole.Body && b.text.text.length > 1 &&
        (b.text.text[0] == CLOSED || b.text.text[0] == OPEN) && b.text.text[1] == ' '

    /** After the fold's line, the quote that opens right under it and what is in that quote. */
    private fun bodyEnd(blocks: List<RBlock>, at: Int): Int {
        val depth = (blocks[at] as TextBlock).nest.depth
        var j = at + 1
        while (j < blocks.size) {
            val nest = blocks[j].nest
            if (nest.depth <= depth) break
            val opens = (0..depth).any { nest.opens(it) }
            if (j == at + 1) {
                if (!nest.opens(depth)) break
            } else if (opens) break
            j++
        }
        return j
    }

    /** The summary without the mark and the space after it; its runs move with the text. */
    private fun label(t: RText): RText {
        if (t.text.length <= MARK) return RText.EMPTY
        val runs = ArrayList<Int>(t.runs.size)
        for (run in 0 until t.runCount) {
            val end = t.end(run) - MARK
            if (end <= 0) continue
            runs += end
            runs += t.style(run)
            runs += t.runs[run * RText.STRIDE + 2]
        }
        return RText(t.text.substring(MARK), runs.toIntArray(), t.targets)
    }

    private const val MARK = 2

    private fun headCard(card: CardPart): CardPart = when (card) {
        CardPart.None -> CardPart.None
        CardPart.Only, CardPart.First -> CardPart.First
        else -> CardPart.Middle
    }

    /** Inside the card of a user's message: what the fold holds stands in it, the last of them at its end if the fold was. */
    private fun carded(body: List<RBlock>, card: CardPart): List<RBlock> {
        if (card == CardPart.None) return body
        return body.mapIndexed { i, b -> b.placed(card = if (i == body.lastIndex && card.last) CardPart.Last else CardPart.Middle) }
    }
}
