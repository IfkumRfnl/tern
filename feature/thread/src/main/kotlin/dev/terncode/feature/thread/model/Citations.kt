// Citing a passage of a reply is ported from T3 Code packages/shared/src/assistantCitations.ts
// (createAssistantTextSelector, formatAssistantCitationHref, serializeAssistantCitation),
// packages/contracts/src/assistantCitations.ts and apps/mobile/src/lib/assistantCitationSelection.ts at 678a906e
// (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.markdown.CodeChunk
import dev.terncode.markdown.CodeKind
import dev.terncode.markdown.Heading
import dev.terncode.markdown.Markdown
import dev.terncode.markdown.Paragraph
import dev.terncode.markdown.TableChunk
import java.net.URLEncoder

/** A passage of reply [messageId]: [start] and [end] count in its words with every run of white space as one. */
class Quote(val messageId: String, val text: String, val start: Int, val end: Int, val prefix: String, val suffix: String)

object Citations {
    /** T3's ASSISTANT_CITATION_MAX_TEXT_LENGTH. */
    const val MOST = 8_000

    /** T3's ASSISTANT_CITATION_CONTEXT_LENGTH. */
    private const val SIDE = 32

    /** The words of a reply as it reads, which is what T3 counts in: no pictures, diagrams or markup. */
    fun plain(markdown: String): String = Markdown.parse(markdown).mapNotNull { b ->
        when (b) {
            is Paragraph -> b.text.text
            is Heading -> b.text.text
            is CodeChunk -> b.text.takeIf { b.fence.kind != CodeKind.MERMAID }
            is TableChunk -> (listOf(b.head.cells) + b.rows).joinToString("\n") { row -> (0 until row.size).joinToString("\n") { row[it].text } }
            else -> null
        }
    }.filter { it.isNotEmpty() }.joinToString("\n")

    /** T3's createAssistantTextSelector: null for a selection of white space only. */
    fun quote(messageId: String, text: String, rawStart: Int, rawEnd: Int): Quote? {
        val words = text.substring(rawStart, rawEnd)
        if (words.isBlank()) return null
        val normalized = squeezed(text)
        var start = squeezed(text.substring(0, rawStart)).length
        if (rawStart > 0 && text[rawStart - 1].isWhitespace() && text[rawStart].isWhitespace()) start -= 1
        val end = squeezed(text.substring(0, rawEnd)).length
        var before = maxOf(0, start - SIDE)
        var after = minOf(normalized.length, end + SIDE)
        // A split pair becomes a replacement character in an address.
        if (splits(normalized, before)) before += 1
        if (splits(normalized, after)) after -= 1
        return Quote(messageId, words, start, end, normalized.substring(before, start), normalized.substring(end, after))
    }

    /**
     * T3's collectMobileAssistantTextSelectors: each place in the reply where the chosen words stand, white space
     * counted as one; none where there are more than 20.
     */
    fun places(messageId: String, plain: String, chosen: String): List<Quote> {
        if (chosen.isBlank()) return emptyList()
        val full = squeezed(plain)
        val words = squeezed(chosen)
        val starts = ArrayList<Int>()
        var at = full.indexOf(words)
        while (at >= 0) {
            starts += at
            at = full.indexOf(words, at + 1)
        }
        if (starts.size > MOST_PLACES) return emptyList()
        return starts.map { start ->
            val end = start + words.length
            var before = maxOf(0, start - SIDE)
            var after = minOf(full.length, end + SIDE)
            if (splits(full, before)) before += 1
            if (splits(full, after)) after -= 1
            Quote(messageId, chosen, start, end, full.substring(before, start), full.substring(end, after))
        }
    }

    private const val MOST_PLACES = 20

    /** What goes into the draft: T3's serializeAssistantCitation. */
    fun link(environmentId: String, threadId: String, q: Quote): String {
        val path = listOf(environmentId, threadId, q.messageId).joinToString("/", transform = ::pathPart)
        val query = listOf("text" to q.text, "start" to q.start.toString(), "end" to q.end.toString(), "prefix" to q.prefix, "suffix" to q.suffix)
            .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        return "[Assistant quote](t3-citation://v1/$path?$query)"
    }

    private fun squeezed(s: String) = WHITE.replace(s, " ")

    private fun splits(s: String, at: Int) = at in 1 until s.length && s[at - 1].isHighSurrogate() && s[at].isLowSurrogate()

    /** encodeURIComponent, and `!'()*` too. */
    private fun pathPart(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

    private val WHITE = Regex("\\s+")
}
