package dev.terncode.markdown

import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.HardLineBreak
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text

/** Inline nodes to [RichText]. Keeps its buffers, so a paragraph costs its text, one array and its targets. */
internal class Inlines(private val options: MarkdownOptions) {
    private val out = RunBuilder()

    /** The nodes from [from] up to, not including, [until]. */
    fun text(from: Node?, until: Node? = null): RichText {
        out.clear()
        siblings(from, until, 0, null)
        return out.done()
    }

    fun target(image: Image): Target = Target(TargetKind.IMAGE, image.destination, image.title)

    fun alt(image: Image): String {
        out.clear()
        siblings(image.firstChild, null, 0, null)
        return out.done().text
    }

    private fun siblings(from: Node?, until: Node?, style: Int, target: Target?) {
        var node = from
        var anchors: Map<Node, Node>? = null
        var link: Target? = null
        var linkEnd: Node? = null
        while (node != null && node !== until) {
            if (node !is HtmlInline || !options.html) {
                add(node, if (link == null) style else style or bitOf(link), link ?: target)
            } else if (node === linkEnd) {
                link = null
                linkEnd = null
            } else if (HtmlTags.name(node.literal) == "a") {
                // Only a link that is closed and leads to a page is one; the words of any other stay.
                val href = if (link == null && target == null && !HtmlTags.closes(node.literal)) HtmlTags.href(node.literal) else null
                if (href != null) {
                    val all = anchors ?: HtmlTags.anchors(node, until).also { anchors = it }
                    linkEnd = all[node]
                    if (linkEnd != null) link = Target(Targets.kind(href), href, null)
                }
            } else tag(node.literal, if (link == null) style else style or bitOf(link), link ?: target)
            node = node.next
        }
    }

    private fun bitOf(link: Target) = if (link.kind == TargetKind.LINK) Style.LINK else Style.MENTION

    private fun tag(tag: String, style: Int, target: Target?) {
        val name = HtmlTags.name(tag)
        when {
            name == "br" -> out.add("\n", style, target)
            name == "img" -> HtmlTags.attribute(tag, "src")?.trim()?.takeIf { it.isNotEmpty() }?.let {
                out.add(HtmlTags.attribute(tag, "alt").orEmpty().ifEmpty { NO_DESCRIPTION }, style or Style.IMAGE, Target(TargetKind.IMAGE, it, null, target))
            }
            !HtmlTags.isKnown(name) -> out.add(tag, style or Style.HTML, target)
        }
    }

    private fun add(node: Node, style: Int, target: Target?) {
        when (node) {
            is Text -> plain(node.literal, style, target)
            is SoftLineBreak ->
                // The line of the source ends where a `<br>` has ended it already.
                if (!options.html || out.length == 0 || out.lastChar != '\n') out.add(if (options.softBreaks) "\n" else " ", style, target)
            is HardLineBreak -> out.add("\n", style, target)
            is Code -> out.add(node.literal, style or Style.CODE, target)
            is StrongEmphasis -> siblings(node.firstChild, null, style or Style.STRONG, target)
            is Emphasis -> siblings(node.firstChild, null, style or Style.EMPHASIS, target)
            is Strikethrough -> siblings(node.firstChild, null, style or Style.STRIKE, target)
            is Link -> link(node, style)
            is Image -> image(node, style, target)
            is HtmlInline -> out.add(node.literal, style or Style.HTML, target)
            is PlainNode -> out.add(node.literal, style, target)
            else -> siblings(node.firstChild, null, style, target)
        }
    }

    private fun link(node: Link, style: Int) {
        val bare = (node.firstChild as? Text)?.takeIf { it.next == null && it.literal == node.destination }?.literal
        val end = if (bare == null) -1 else scriptMark(bare)
        if (end > 0) {
            val address = bare!!.substring(0, end)
            out.add(address, style or Style.LINK, Target(TargetKind.LINK, address, null))
            return plain(bare.substring(end), style, null)
        }
        val kind = Targets.kind(node.destination)
        val bit = if (kind == TargetKind.LINK) Style.LINK else Style.MENTION
        siblings(node.firstChild, null, style or bit, Target(kind, node.destination, node.title))
    }

    /**
     * Where a bare address runs into Chinese, Japanese or Arabic punctuation, which ends it as a space would (T3
     * markdownLinks.ts, `scriptPunctuationAfterAscii`, at bd8b92385, MIT, see NOTICE); -1 where it does not.
     */
    private fun scriptMark(address: String): Int {
        if (!address.startsWith("http://", ignoreCase = true) && !address.startsWith("https://", ignoreCase = true)) return -1
        val at = address.indexOfFirst { it !in '!'..'~' }
        if (at < 0) return -1
        val c = address[at]
        val script = c in '\u3000'..'\u303f' || c in '\uff00'..'\uffef' || c in "\u060c\u061b\u061f\u06d4"
        return if (script && !c.isLetterOrDigit()) at else -1
    }

    private fun image(node: Image, style: Int, link: Target?) {
        val target = Target(TargetKind.IMAGE, node.destination, node.title, link)
        val before = out.length
        // The description is text only: whatever styles are written in it are not part of it.
        description(node.firstChild, style or Style.IMAGE, target)
        if (out.length == before) out.add(NO_DESCRIPTION, style or Style.IMAGE, target)
    }

    private fun description(from: Node?, style: Int, target: Target) {
        var node = from
        while (node != null) {
            when (node) {
                is Text -> out.add(node.literal, style, target)
                is Code -> out.add(node.literal, style, target)
                is SoftLineBreak, is HardLineBreak -> out.add(" ", style, target)
                else -> description(node.firstChild, style, target)
            }
            node = node.next
        }
    }

    private fun plain(text: String, style: Int, target: Target?) {
        val mentions = options.mentions
        if (mentions.isEmpty || target != null) return out.add(text, style, target)
        var from = 0
        var found = mentions.next(text, 0, out.lastChar)
        while (found >= 0) {
            val at = (found ushr 32).toInt()
            val end = found.toInt()
            out.add(text.substring(from, at), style, null)
            val source = text.substring(at, end)
            val kind = if (source.startsWith(MODEL_PREFIX)) TargetKind.MODEL else TargetKind.SKILL
            out.add(source, style or Style.MENTION, Target(kind, source, null))
            from = end
            found = mentions.next(text, end, out.lastChar)
        }
        out.add(if (from == 0) text else text.substring(from), style, null)
    }

    private companion object {
        const val NO_DESCRIPTION = "￼"
        const val MODEL_PREFIX = "model:"
    }
}

/** Collects text and merges neighbouring pieces that look the same. */
internal class RunBuilder {
    private val text = StringBuilder()
    private var runs = IntArray(16 * RichText.STRIDE)
    private var count = 0
    private val targets = ArrayList<Target>()

    val length: Int get() = text.length
    val lastChar: Char get() = if (text.isEmpty()) ' ' else text[text.length - 1]

    fun clear() {
        text.setLength(0)
        count = 0
        targets.clear()
    }

    fun add(piece: String, style: Int, target: Target?) {
        if (piece.isEmpty()) return
        text.append(piece)
        val index = indexOf(target)
        if (count > 0 && runs[count - 2] == style && runs[count - 1] == index) {
            runs[count - RichText.STRIDE] = text.length
            return
        }
        if (count + RichText.STRIDE > runs.size) runs = runs.copyOf(runs.size * 2)
        runs[count++] = text.length
        runs[count++] = style
        runs[count++] = index
    }

    private fun indexOf(target: Target?): Int {
        if (target == null) return -1
        if (targets.isEmpty() || targets[targets.size - 1] !== target) targets += target
        return targets.size - 1
    }

    fun done(): RichText {
        if (text.isEmpty()) return RichText.EMPTY
        val own = if (targets.isEmpty()) RichText.NO_TARGETS else targets.toTypedArray()
        return RichText(text.toString(), runs.copyOf(count), own)
    }
}
