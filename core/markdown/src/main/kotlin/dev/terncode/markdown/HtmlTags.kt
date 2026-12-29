// What HTML in a message shows as is ported from T3 Code apps/mobile/src/lib/markdownDocument.ts (`markdownHtmlContent`,
// `anchorMarkdown`, `htmlTagMarkdown`, `attribute`, `decodeHtmlEntities`) at bd8b92385 (MIT, see NOTICE). Unlike there a tag
// that HTML does not have stays as it was written: `List<String>` is no markup.
package dev.terncode.markdown

import java.util.IdentityHashMap
import org.commonmark.node.HtmlInline
import org.commonmark.node.Node

/** Tags in a message. Only links, line breaks and pictures do something; no other tag of HTML is shown, and nothing in one runs. */
internal object HtmlTags {
    /** Lower case, without the slash; empty for a comment or a declaration. */
    fun name(tag: String): String {
        var at = 1
        if (tag.getOrNull(at) == '/') at++
        val from = at
        while (at < tag.length && tag[at].isLetterOrDigit()) at++
        return tag.substring(from, at).lowercase()
    }

    fun closes(tag: String) = tag.startsWith("</")

    fun isKnown(name: String) = name.isEmpty() || name in KNOWN

    /** Where a link may lead: a page or a mail address. Null for any other. */
    fun href(tag: String): String? = attribute(tag, "href")?.trim()?.takeIf { h -> SCHEMES.any { h.startsWith(it, ignoreCase = true) } }

    fun attribute(tag: String, name: String): String? {
        for (m in ATTRIBUTE.findAll(tag)) if (m.groupValues[1].equals(name, ignoreCase = true)) return decoded(m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: "")
        return null
    }

    fun decoded(text: String): String = if ('&' !in text) text else ENTITY.replace(text) { m ->
        val number = m.groupValues[1].toIntOrNull() ?: m.groupValues[2].toIntOrNull(16)
        if (number != null) return@replace if (number in 1..0x10FFFF && number !in 0xD800..0xDFFF) String(Character.toChars(number)) else m.value
        NAMED[m.value.lowercase()] ?: m.value
    }

    /** The links among the siblings from [first] to [until]: the tag that opens each, and the one that closes it. */
    fun anchors(first: Node, until: Node?): Map<Node, Node> {
        val out = IdentityHashMap<Node, Node>()
        val open = ArrayList<Node>()
        var node: Node? = first
        while (node != null && node !== until) {
            if (node is HtmlInline && name(node.literal) == "a") {
                if (!closes(node.literal)) open += node else open.removeLastOrNull()?.let { out[it] = node!! }
            }
            node = node.next
        }
        return out
    }

    /** The end of the tag or comment that begins at [at], or -1: then it is text. [lastComment]: where the last comment ends. */
    fun end(text: String, at: Int, lastComment: Int): Int {
        if (text.startsWith("<!--", at)) return if (at + 4 > lastComment) -1 else text.indexOf("-->", at + 4) + 3
        val letter = text.getOrNull(if (text.getOrNull(at + 1) == '/') at + 2 else at + 1) ?: return -1
        if (letter !in 'a'..'z' && letter !in 'A'..'Z') return -1
        var quote = ' '
        for (i in at + 1 until minOf(text.length, at + LONGEST)) {
            val c = text[i]
            if (quote != ' ') {
                if (c == quote) quote = ' '
            } else if (c == '"' || c == '\'') quote = c else if (c == '>') return i + 1
        }
        return -1
    }

    private const val LONGEST = 4096
    private val SCHEMES = listOf("http:", "https:", "mailto:")
    private val ATTRIBUTE = Regex("([\\w:-]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))")
    private val ENTITY = Regex("&(?:#(\\d{1,8})|#x([0-9a-f]{1,8})|amp|apos|gt|lt|nbsp|quot);", RegexOption.IGNORE_CASE)
    private val NAMED = mapOf("&amp;" to "&", "&apos;" to "'", "&gt;" to ">", "&lt;" to "<", "&nbsp;" to "\u00a0", "&quot;" to "\"")
    private val KNOWN = (
        "a abbr address article aside audio b bdi bdo big blockquote body br button caption center cite code col colgroup dd del details dfn div dl dt em " +
            "figcaption figure font footer form h1 h2 h3 h4 h5 h6 head header hr html i iframe img input ins kbd label li link main mark meta nav ol p picture " +
            "pre q rp rt ruby s samp script section small source span strike strong style sub summary sup table tbody td tfoot th thead time title tr tt u ul var video wbr"
        ).split(' ').toHashSet()
}

/** A block of HTML as words, links and pictures. */
internal class HtmlLeaf(private val text: String) {
    /** Words, or a picture where [image] is there. */
    class Part(val words: RichText, val image: Target? = null)

    private val out = RunBuilder()
    private val parts = ArrayList<Part>()
    private var breaks = 0
    private var space = false
    private var bold = 0

    fun parts(): List<Part> {
        val tags = tags()
        val closing = closings(tags)
        var at = 0
        var link: Target? = null
        var until = -1
        for ((i, tag) in tags.withIndex()) {
            words(text.substring(at, tag.first), link)
            at = tag.last + 1
            val t = text.substring(tag.first, at)
            val name = HtmlTags.name(t)
            when {
                i == until -> link = null
                name == "a" -> if (link == null && closing[i] >= 0) HtmlTags.href(t)?.let {
                    link = Target(Targets.kind(it), it, null)
                    until = closing[i]
                }
                name == "br" -> breaks = minOf(breaks + 1, 2)
                name == "img" -> HtmlTags.attribute(t, "src")?.trim()?.takeIf { it.isNotEmpty() }?.let { picture(it, HtmlTags.attribute(t, "alt").orEmpty(), link) }
                name == "summary" -> {
                    breaks = 2
                    bold = if (HtmlTags.closes(t)) 0 else Style.STRONG
                }
                name in APART -> breaks = 2
                name in LINES -> breaks = maxOf(breaks, 1)
                !HtmlTags.isKnown(name) -> words(t, link)
            }
        }
        words(text.substring(at), link)
        flush()
        return parts
    }

    private fun tags(): List<IntRange> {
        val found = ArrayList<IntRange>()
        val lastComment = text.lastIndexOf("-->")
        var at = text.indexOf('<')
        while (at >= 0) {
            val end = HtmlTags.end(text, at, lastComment)
            if (end > 0) found += at until end
            at = text.indexOf('<', if (end > 0) end else at + 1)
        }
        return found
    }

    /** For each tag that opens a link the one that closes it, -1 for every other. */
    private fun closings(tags: List<IntRange>): IntArray {
        val closing = IntArray(tags.size) { -1 }
        val open = ArrayList<Int>()
        for ((i, r) in tags.withIndex()) {
            val t = text.substring(r.first, r.last + 1)
            if (HtmlTags.name(t) != "a") continue
            if (!HtmlTags.closes(t)) open += i else open.removeLastOrNull()?.let { closing[it] = i }
        }
        return closing
    }

    /** White space is one space, and none where a line begins. */
    private fun words(raw: String, link: Target?) {
        if (raw.isEmpty()) return
        val style = bold or if (link == null) 0 else if (link.kind == TargetKind.LINK) Style.LINK else Style.MENTION
        val piece = StringBuilder(raw.length)
        for (c in HtmlTags.decoded(raw)) {
            if (c == ' ' || c == '\n' || c == '\t' || c == '\r') {
                space = true
                continue
            }
            if (out.length + piece.length > 0) {
                if (breaks > 0) repeat(breaks) { piece.append('\n') } else if (space) piece.append(' ')
            }
            breaks = 0
            space = false
            piece.append(c)
        }
        out.add(piece.toString(), style, link)
    }

    private fun picture(src: String, alt: String, link: Target?) {
        flush()
        parts += Part(RichText.plain(alt), Target(TargetKind.IMAGE, src, null, link))
    }

    private fun flush() {
        if (out.length > 0) parts += Part(out.done())
        out.clear()
        breaks = 0
        space = false
    }

    private companion object {
        val APART = setOf("p", "div", "details", "h1", "h2", "h3", "h4", "h5", "h6", "table", "ul", "ol", "blockquote", "pre", "hr", "section")
        val LINES = setOf("li", "tr", "dt", "dd")
    }
}
