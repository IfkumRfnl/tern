// Ported from T3 Code packages/shared/src/pullRequestComposerTrigger.ts and packages/shared/src/markdownLinks.ts
// (SCRIPT_PUNCTUATION) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.foldSearchText
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.words
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put

/** What the host completes while a comment is written: `@login`, and the signs its references begin with. */
data class Completes(val mentions: Boolean, val signs: List<String>) {
    val isNothing: Boolean get() = !mentions && signs.isEmpty()
}

internal val Pull.completes: Completes get() = json.at("capabilities").let { Completes(it.flag("mentions"), it.texts("referenceSigils")) }

/** The `@login`, `#123` or `!123` being typed; [start] until [end] of the text. */
internal data class Typing(val sign: Char, val query: String, val start: Int, val end: Int) {
    val isMention: Boolean get() = sign == '@'
}

/** A suggestion: [token] goes into the text. */
internal data class Completion(val token: String, val title: String, val about: String = "", val avatar: String = "")

internal object PullCompletions {
    const val MOST = 6
    private const val MOST_QUERY = 100
    private val Token = Regex("^(?:(\\(*)@([\\p{L}\\p{N}_][\\p{L}\\p{M}\\p{N}_.-]*)?|([#!])([\\p{L}\\p{N}_-][\\p{L}\\p{M}\\p{N}_-]*)?)$")

    private fun isScriptPunctuation(c: Char): Boolean {
        if (c !in '\u3000'..'\u303f' && c !in '\uff00'..'\uffef' && c != '\u060c' && c != '\u061b' && c != '\u061f' && c != '\u06d4') return false
        return when (Character.getType(c).toByte()) {
            Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION, Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION,
            Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION, Character.MATH_SYMBOL, Character.CURRENCY_SYMBOL, Character.MODIFIER_SYMBOL, Character.OTHER_SYMBOL -> true
            else -> false
        }
    }

    private fun isEdge(c: Char) = c.isWhitespace() || c == '\u00a0' || isScriptPunctuation(c)

    /** What is typed at [caret], when the caret is at its end and the host completes it. */
    fun typing(text: String, caret: Int, completes: Completes): Typing? {
        val end = caret.coerceIn(0, text.length)
        val next = text.getOrNull(end)
        val closes = next == ')'
        if (next != null && !isEdge(next) && !closes) return null
        var start = end
        while (start > 0 && !isEdge(text[start - 1])) start--
        val m = Token.find(text.substring(start, end)) ?: return null
        val sign = m.groups[3]?.value
        if (sign != null) return if (!closes && sign in completes.signs) Typing(sign[0], m.groups[4]?.value.orEmpty(), start, end) else null
        return if (completes.mentions) Typing('@', m.groups[2]?.value.orEmpty(), start + (m.groups[1]?.value?.length ?: 0), end) else null
    }

    class Inserted(val text: String, val caret: Int, val stillTypes: Boolean)

    /** [token] in the place of what was typed, the caret past the space after it; before `)` and the like there is none. */
    fun insert(text: String, at: Typing, token: String): Inserted {
        val next = text.getOrNull(at.end)
        val still = next == ')' || next != null && isScriptPunctuation(next)
        val hasSpace = next == ' ' || next == '\t'
        val put = if (still || hasSpace) token else "$token "
        return Inserted(text.replaceRange(at.start, at.end, put), at.start + put.length + if (hasSpace) 1 else 0, still)
    }

    /** What the host is asked, once typing rests: at most 100 characters, a number without its first zeros. */
    fun search(at: Typing): String {
        var cut = at.query.take(MOST_QUERY)
        if (cut.length < at.query.length && cut.last().isHighSurrogate()) cut = cut.dropLast(1)
        return if (at.isMention) cut else number(cut)
    }

    private fun number(q: String) = if (q.isNotEmpty() && q.all { it in '0'..'9' }) q.trimStart('0').ifEmpty { "0" } else q

    /** The payload of `pullRequests.filterOptions`. */
    fun ask(to: JsonObjectBuilder, projectId: String, sign: Char, query: String) {
        to.put("kind", if (sign == '@') "authors" else "references")
        to.put("projectId", projectId)
        if (sign != '@') to.put("sigil", sign.toString())
        if (query.isNotEmpty()) to.put("query", query)
    }

    /** The host's [options] narrowed to what is typed now: an older answer stays of use while the next is on its way. */
    fun of(at: Typing, options: JsonElement?): List<Completion> {
        val needle = foldSearchText(at.query)
        if (at.isMention) return options.list("authors").filter { needle in foldSearchText(it.words("login")) || needle in foldSearchText(it.words("name")) }.take(MOST).map {
            val login = it.words("login")
            Completion("@$login", login, it.words("name").takeIf { n -> n != login }.orEmpty(), it.words("avatarUrl"))
        }
        val number = number(needle)
        return options.list("references").filter { it.words("reference").startsWith(at.sign) && (it.int("number").toString().startsWith(number) || needle in foldSearchText(it.words("title"))) }.take(MOST).map {
            Completion(it.words("reference"), it.words("title"), it.text("state").orEmpty().replaceFirstChar(Char::uppercase))
        }
    }
}
