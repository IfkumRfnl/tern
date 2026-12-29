// Quotes and context records in the draft as chips is ported from T3 Code apps/mobile/src/lib/composerContext.ts
// (composerContextEditorTokens), lib/composerChipPresentation.ts and packages/shared/src/assistantCitations.ts
// (assistantCitationLabel, withAssistantCitationComment, formatAssistantCitationHref) at 678a906e (MIT, see NOTICE).
// T3's editor is native; here Compose's field shows each link as its label and takes it out whole.
package dev.terncode.feature.composer.field

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import java.net.URLDecoder
import java.net.URLEncoder

/** A quote or a context record in the draft: its link from [start] to [end], and what the chip says. */
data class DraftChip(val start: Int, val end: Int, val href: String, val label: String, val quote: Boolean) {
    /** Where it stands in the shown text, [shownStart] until [shownEnd]. */
    var shownStart = 0
    var shownEnd = 0
}

object DraftChips {
    fun of(text: CharSequence): List<DraftChip> {
        val links = if (text.contains("](t3-")) LINK.findAll(text).toList() else emptyList()
        // A secret's reference names its file for the agent; the user sees only the name (T3 `pastedSecretReferenceFiles`).
        val secrets = if (text.contains(PastedKeys.REFERENCE_END)) PastedKeys.REFERENCE.findAll(text).toList() else emptyList()
        if (links.isEmpty() && secrets.isEmpty()) return emptyList()
        var shift = 0
        return (links + secrets).sortedBy { it.range.first }.map { m ->
            if (m.groupValues.size < 3 || !m.value.startsWith("[")) return@map secret(m).also { shift = place(it, m, shift) }
            val href = m.groupValues[2]
            val quote = href.startsWith(QUOTE)
            val label = if (quote) quoteLabel(href) else m.groupValues[1].replace(WHITE, " ").trim()
            DraftChip(m.range.first, m.range.last + 1, href, label, quote).also { shift = place(it, m, shift) }
        }
    }

    private fun secret(m: MatchResult) = DraftChip(m.range.first, m.range.last + 1, "", "secret ${m.groupValues[1]}", quote = false)

    /** Where the chip stands in the shown text; the shift of what comes after it. */
    private fun place(chip: DraftChip, m: MatchResult, shift: Int): Int {
        val shown = shown(chip.label).length
        chip.shownStart = m.range.first + shift
        chip.shownEnd = chip.shownStart + shown
        return shift + shown - (m.range.last + 1 - m.range.first)
    }

    /** What the chip shows. */
    fun shown(label: String) = " $label "

    /** T3's assistantCitationLabel: the comment, or else the quoted words, at most 64 characters. */
    fun quoteLabel(href: String): String {
        val query = query(href)
        val preview = (query["comment"]?.trim()?.ifEmpty { null } ?: query["text"].orEmpty()).replace(WHITE, " ")
        if (preview.length <= MOST_LABEL) return preview
        var end = MOST_LABEL
        if (preview[end - 1].isHighSurrogate() && preview[end].isLowSurrogate()) end -= 1
        return preview.substring(0, end) + "…"
    }

    /** T3's withAssistantCitationComment: the same quote with [comment], or without one where it is blank. */
    fun withComment(href: String, comment: String): String {
        val base = href.substringBefore('?')
        val kept = href.substringAfter('?', "").split('&').filter { it.isNotEmpty() && it.substringBefore('=') != "comment" }
        val trimmed = comment.trim()
        val all = if (trimmed.isEmpty()) kept else kept + ("comment=" + URLEncoder.encode(trimmed, "UTF-8"))
        return "$base?${all.joinToString("&")}"
    }

    /** The comment of a quote, or "". */
    fun comment(href: String): String = query(href)["comment"].orEmpty()

    /** The link of a quote with its label, as the draft holds it. */
    fun quoteLink(href: String) = "[Assistant quote]($href)"

    private fun query(href: String): Map<String, String> =
        href.substringAfter('?', "").split('&').filter { '=' in it }.associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=')) }

    private fun decode(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

    private const val QUOTE = "t3-citation://v1/"
    private const val MOST_LABEL = 64
    private val WHITE = Regex("\\s+")

    // `[label](t3-citation://v1/…)` or `[label](t3-context://v1/…)`; Android's regex wants every bracket escaped.
    private val LINK = Regex("\\[([^\\[\\]\\n]{0,512})\\]\\((t3-(?:citation|context)://v1/[^\\s)]{1,65536})\\)")
}

/** Each chip's link shown as its label, in the chip's colours. */
internal class ChipsShown(private val style: SpanStyle) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        for (c in DraftChips.of(asCharSequence()).asReversed()) {
            val shown = DraftChips.shown(c.label)
            replace(c.start, c.end, shown)
            addStyle(style, c.start, c.start + shown.length)
        }
    }
}

/** An edit that would cut into a chip takes the whole chip, as T3's editor does with a token. */
internal object ChipsWhole : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount != 1) return
        val chips = DraftChips.of(originalText)
        if (chips.isEmpty()) return
        val was = changes.getOriginalRange(0)
        var from = was.min
        var to = was.max
        for (c in chips) if (from < c.end && to > c.start && (from > c.start || to < c.end)) {
            from = minOf(from, c.start)
            to = maxOf(to, c.end)
        }
        if (from == was.min && to == was.max) return
        val now = changes.getRange(0)
        val inserted = asCharSequence().substring(now.min, now.max)
        revertAllChanges()
        replace(from, to, inserted)
        selection = TextRange(from + inserted.length)
    }
}
