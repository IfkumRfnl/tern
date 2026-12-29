package dev.terncode.feature.thread.text

import android.text.Layout
import dev.terncode.feature.thread.ThreadChoices
import dev.terncode.feature.thread.model.BlockKey
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.CodeLabels
import dev.terncode.feature.thread.model.CodeWrap
import dev.terncode.feature.thread.model.diffCounts
import dev.terncode.feature.thread.model.diffLines
import dev.terncode.markdown.CodeKind
import dev.terncode.markdown.highlight.Highlight
import dev.terncode.markdown.highlight.Highlighter
import dev.terncode.markdown.highlight.Inks
import dev.terncode.markdown.highlight.Language
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.max

/** Code blocks and diffs of the timeline. Any thread. */
internal class CodeMaker {
    private val highlighter = Highlighter()

    /** The blocks whose lines the user wants the other way than usual. */
    private val wrapped: MutableSet<BlockKey> = Collections.newSetFromMap(ConcurrentHashMap())

    fun isWrapped(key: BlockKey) = (key in wrapped) != ThreadChoices.wraps

    fun toggleWrap(key: BlockKey): Boolean = if (wrapped.remove(key)) false else wrapped.add(key)

    /** Colours that are there without work, or any at all. */
    fun colours(text: String, language: String, keep: Boolean, now: Boolean, state: Int = 0): Highlight? {
        val l = Language.of(language) ?: return null
        return if (now) highlighter.highlight(l, text, state, keep) else highlighter.cached(l, text, state)
    }

    /** Whether [block] is drawn without the colours it will have. */
    fun lacksColours(block: CodeBlock): Boolean =
        colourable(block) && colours(CodeWrap.withoutTabs(block.head), block.info.language, keep = true, now = false) == null

    private fun colourable(block: CodeBlock) = !block.info.isDiff && block.info.kind == CodeKind.CODE && Language.of(block.info.language) != null

    /** [plain]: without waiting for colours that are not there yet. */
    fun make(look: Look, b: CodeBlock, place: Place, plain: Boolean = false): CodeDrawn = Maker(look, b, place, plain).make()

    private inner class Maker(private val look: Look, private val b: CodeBlock, private val place: Place, private val plain: Boolean) {
        private val edge = max(1, look.px(1f))
        private val isDiff = b.info.isDiff
        private val headHeight = look.px(HEAD)
        private val writer = Writer(look)
        private val inner = place.width - 2 * edge
        private var moreIcon = 0f

        fun make(): CodeDrawn {
            val body = body()
            val pad = look.px(if (isDiff) DIFF_PAD else PAD_Y)
            val whole = body.height + 2 * pad + if (b.lines > shownLines()) look.px(LIMIT) else 0
            val clipped = whole > look.px(LIMIT)
            val bodyHeight = if (clipped) look.px(CLIP) else whole
            val more = if (clipped) more() else null
            val inside = edge + headHeight + bodyHeight + (if (clipped) edge + look.px(MORE) else 0) + edge
            val room = Room(look, b, inside)
            val top = room.content.toFloat()
            val bodyTop = top + edge + headHeight
            val x = place.left + edge + if (isDiff) 0 else look.px(PAD_X)
            val frame = CodeFrame(
                place.left.toFloat(), top, (place.left + place.width).toFloat(), bodyTop, bodyTop + bodyHeight, top + inside, x.toFloat(), bodyTop + pad,
            )
            val ends = CodeDrawn.Ends(if (isDiff) 0f else look.px(PAD_X).toFloat(), moreIcon)
            return CodeDrawn(look, room.height, frame, CodeDrawn.Parts(head(), body, more), room.card, isDiff && b.info.path.isNotEmpty(), ends)
        }

        private fun shownLines() = b.head.count { it == '\n' } + 1

        private fun body(): Recorded {
            if (isDiff) return DiffPlate.of(look, diffLines(b.head), inner)
            val text = CodeWrap.withoutTabs(b.head)
            val keep = b.complete || b.lines > shownLines()
            val colours = if (b.info.kind == CodeKind.CODE) colours(text, b.info.language, keep, now = !plain) else null
            val columns = if (isWrapped(b.key)) max(1, ((inner - 2 * look.px(PAD_X)) / look.codeText.advance).toInt()) else 0
            return CodePlates.of(look, CodePiece(text, colours, columns, Inks.isChats(b.info.language)), inner - 2 * look.px(PAD_X))
        }

        private fun head(): Recorded {
            val parts = ArrayList<LinePlate.Placed>(3)
            if (isDiff) diffHead(parts) else parts += middle(writer.line(CodeLabels.of(b.info.label).ifEmpty { "Text" }, look.caption, place.width - look.px(TWO_BUTTONS)), look.px(PAD_X) + edge)
            return LinePlate(place.width, headHeight, parts)
        }

        private fun diffHead(parts: MutableList<LinePlate.Placed>) {
            val (added, removed) = diffCounts(b.code.all)
            var right = place.width - edge - look.px(BUTTON)
            if (removed > 0) right = put("−$removed", look.removed, right, parts) - look.px(5f)
            if (added > 0 || removed == 0) right = put("+$added", look.added, right, parts)
            if (b.info.path.isEmpty()) {
                parts += middle(writer.line("Diff", look.caption, right - look.px(4f + PAD_X)), look.px(PAD_X) + edge)
                return
            }
            val x = look.px(PATH) + edge
            parts += middle(writer.line(b.info.path, look.captionPath, right - look.px(4f) - x, head = true), x)
        }

        private fun put(text: String, ink: Ink, right: Int, parts: MutableList<LinePlate.Placed>): Int {
            val line = writer.line(text, ink, look.room / 2)
            val x = right - ceil(line.getLineMax(0)).toInt()
            parts += middle(line, x)
            return x
        }

        private fun middle(line: Layout, x: Int) = LinePlate.Placed(line, x.toFloat(), edge + (headHeight - line.height) / 2f)

        /** The words of the button; its icon stands before them. */
        private fun more(): Recorded {
            val height = look.px(MORE)
            val line = writer.line(if (b.complete) "Show all ${b.lines} lines" else "${b.lines} lines so far", look.more, place.width - look.px(2 * MORE_ICON))
            moreIcon = (place.width - line.getLineMax(0) - look.px(MORE_ICON)) / 2
            return LinePlate(place.width, height, listOf(LinePlate.Placed(line, moreIcon + look.px(MORE_ICON), (height - line.height) / 2f)))
        }
    }

    companion object {
        const val HEAD = 36f
        const val MORE = 48f
        const val BUTTON = 48f

        /** About 12 lines are seen of a block that is clipped: one that is longer than 17 lines of 23 with their padding. */
        const val CLIP = 304f
        private const val LIMIT = 415f

        /** T3 EnrichedMarkdownText codeBlock: `padding: 12`. */
        private const val PAD_X = 12f
        private const val PAD_Y = 10f
        private const val DIFF_PAD = 6f
        private const val TWO_BUTTONS = 116f
        private const val PATH = 36f
        private const val MORE_ICON = 24f
    }
}
