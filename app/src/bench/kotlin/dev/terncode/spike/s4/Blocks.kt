package dev.terncode.spike.s4

import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.AnnotatedString

/** Inline and token styles. Neutral, so the Compose and Canvas variants start from the same data. */
internal object Span {
    const val BOLD = 0
    const val CODE = 1
    const val LINK = 2
    const val KEY = 3
    const val STR = 4
    const val NUM = 5
    const val FN = 6
    const val COM = 7
    const val ADD = 8
    const val DEL = 9
    const val H1 = 10
    const val H2 = 11
    const val MONO = 12
    const val COUNT = 13
}

internal enum class Role { BODY, H1, H2, LABEL, CELL, CODE }

/** Text plus (start, end, kind) triples. The annotated form is filled off the main thread and is not part of equality. */
@Immutable
internal class RichText(val text: String, val spans: IntArray) {
    @Volatile var annotated: AnnotatedString? = null

    override fun equals(other: Any?) =
        this === other || (other is RichText && text == other.text && spans.contentEquals(other.spans))

    override fun hashCode() = text.hashCode()

    companion object {
        val NO_SPANS = IntArray(0)
        fun plain(text: String) = RichText(text, NO_SPANS)
    }
}

internal class SpanList {
    private var a = IntArray(24)
    private var n = 0

    fun add(start: Int, end: Int, kind: Int) {
        if (end <= start) return
        if (n + 3 > a.size) a = a.copyOf(a.size * 2)
        a[n++] = start
        a[n++] = end
        a[n++] = kind
    }

    fun addAll(spans: IntArray, shift: Int) {
        var i = 0
        while (i < spans.size) {
            add(spans[i] + shift, spans[i + 1] + shift, spans[i + 2])
            i += 3
        }
    }

    fun done(): IntArray = if (n == 0) RichText.NO_SPANS else a.copyOf(n)
}

/** One lazy item. [box] holds the platform layouts of the Canvas variants, built off the main thread. */
@Immutable
internal sealed class Block(val type: Int) {
    @Volatile var box: TextBox? = null
}

internal class TextBlock(val role: Role, val rich: RichText, val marker: String? = null) : Block(1) {
    override fun equals(other: Any?) = this === other ||
        (other is TextBlock && role == other.role && marker == other.marker && rich == other.rich)

    override fun hashCode() = rich.hashCode()
}

/** Up to 40 lines of one fence. [group] ties the chunks of a fence together for horizontal scroll. */
internal class CodeBlock(
    val group: Int,
    val code: RichText,
    val lines: Int,
    val cols: Int,
    val first: Boolean,
    val last: Boolean,
    val marks: ByteArray?,
) : Block(2) {
    override fun equals(other: Any?) = this === other || (other is CodeBlock && group == other.group &&
        first == other.first && last == other.last && code == other.code)

    override fun hashCode() = code.hashCode()
}

internal class TableBlock(val rows: List<List<RichText>>) : Block(3) {
    override fun equals(other: Any?) = this === other || (other is TableBlock && rows == other.rows)
    override fun hashCode() = rows.hashCode()
}

internal class UserBlock(val rich: RichText) : Block(4)

internal class WorkBlock(val rich: RichText) : Block(5)

internal class ImageBlock(val heightDp: Int, val color: Int) : Block(6)

internal class Item(val key: Long, val block: Block)

/** Whole-message form: every block joined into one string, for the plain and whole-node variants. */
internal fun assemble(blocks: List<Block>): RichText {
    val sb = StringBuilder()
    val spans = SpanList()
    for (b in blocks) {
        if (sb.isNotEmpty()) sb.append(if (b is TextBlock && b.marker != null) "\n" else "\n\n")
        val at = sb.length
        when (b) {
            is TextBlock -> {
                if (b.marker != null) sb.append(b.marker).append(' ')
                spans.addAll(b.rich.spans, sb.length)
                sb.append(b.rich.text)
                if (b.role == Role.H1) spans.add(at, sb.length, Span.H1)
                if (b.role == Role.H2) spans.add(at, sb.length, Span.H2)
            }
            is CodeBlock -> {
                sb.append(b.code.text)
                spans.add(at, sb.length, Span.MONO)
                spans.addAll(b.code.spans, at)
            }
            is TableBlock -> {
                b.rows.joinTo(sb, "\n") { row -> row.joinToString(" | ") { it.text } }
                spans.add(at, sb.length, Span.MONO)
            }
            is UserBlock -> sb.append(b.rich.text)
            is WorkBlock -> sb.append(b.rich.text)
            is ImageBlock -> sb.append("[image]")
        }
    }
    return RichText(sb.toString(), spans.done())
}
