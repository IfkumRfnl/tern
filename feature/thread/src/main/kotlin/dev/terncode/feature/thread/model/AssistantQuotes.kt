// The parts of a quote's link follow T3 Code packages/shared/src/assistantCitations.ts (`parseAssistantCitationHref`,
// `assistantCitationsToPlainText`) at bd8b92385, MIT, see NOTICE.
package dev.terncode.feature.thread.model

import java.net.URLDecoder

/**
 * What a message quotes of a reply. T3 shows each as a chip that only says "Assistant quote"; here it is the quoted words
 * behind a bar, as a quote reads anywhere, with what was said about them under it. A tap still opens the whole quote.
 */
internal object AssistantQuotes {
    /** [text] as Markdown to show: a quote that begins a line stands by itself, one within a sentence stays in it, shorter. */
    fun shown(text: String): String {
        if (PREFIX !in text) return text
        var isCode = false
        return text.split('\n').joinToString("\n") { line ->
            if (FENCE.containsMatchIn(line)) isCode = !isCode
            if (isCode || PREFIX !in line) line else shownLine(line)
        }
    }

    /** [text] in plain words, for where one line is all there is. */
    fun plain(text: String): String =
        if (PREFIX !in text) text else LINK.replace(text) { m -> listOfNotNull("“${wordsOf(m, SHORT)}”", part(m, "comment").ifEmpty { null }).joinToString(" ") }

    private fun shownLine(line: String): String {
        val out = ArrayList<String>()
        var at = 0
        while (true) {
            val m = LINK.matchAt(line, line.indexOfNot(' ', at)) ?: break
            out += "> [${escape(wordsOf(m, LONG))}](${m.groupValues[1]})"
            part(m, "comment").ifEmpty { null }?.let { out += it }
            at = m.range.last + 1
        }
        val rest = LINK.replace(line.substring(at)) { m -> "“[${escape(wordsOf(m, SHORT))}](${m.groupValues[1]})”" }
        if (out.isEmpty()) return rest
        if (rest.isNotBlank()) out += rest.trim()
        return out.joinToString("\n\n", "\n", "\n")
    }

    private fun String.indexOfNot(c: Char, from: Int): Int {
        var i = from
        while (i < length && this[i] == c) i++
        return i
    }

    private fun wordsOf(m: MatchResult, most: Int): String {
        val words = part(m, "text").replace(WHITE, " ").ifEmpty { "Quote" }
        if (words.length <= most) return words
        val soft = words.lastIndexOf(' ', most).takeIf { it > most / 2 } ?: most
        return words.substring(0, if (words[soft - 1].isHighSurrogate()) soft - 1 else soft).trimEnd() + "…"
    }

    private fun part(m: MatchResult, name: String): String {
        val raw = m.groupValues[1].substringAfter('?', "").split('&').firstOrNull { it.startsWith("$name=") } ?: return ""
        return runCatching { URLDecoder.decode(raw.substring(name.length + 1), "UTF-8") }.getOrDefault("").trim()
    }

    /** What would be markup in a link's label, an address in it too. */
    private fun escape(s: String) = s.replace(MARKUP, "\\\\$0")

    private const val PREFIX = "](t3-citation://v1/"
    private const val LONG = 160
    private const val SHORT = 48
    private val LINK = Regex("""\[(?:\\.|[^\]\\])*]\((t3-citation://v1/[^)\s]+)\)""")
    private val WHITE = Regex("\\s+")
    private val FENCE = Regex("^ {0,3}(?:```|~~~)")
    private val MARKUP = Regex("[\\\\\\[\\]*_`~<&|$^:@!]")
}
