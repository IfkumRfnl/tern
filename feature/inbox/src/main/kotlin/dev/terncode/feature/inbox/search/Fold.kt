// Ported from T3 Code 58a4e59 (MIT, see NOTICE): packages/shared/src/paletteSearch.ts, folding and word starts.
package dev.terncode.feature.inbox.search

import java.text.Normalizer
import java.util.Locale

/** [start, end) in UTF-16 units of the text that was searched. */
data class SearchRange(val start: Int, val end: Int)

/** Case- and accent-folded text, one unit per source unit, and where words start in it. */
internal class SearchField(val text: String, val wordStarts: BooleanArray) {
    fun startsWord(at: Int) = at < wordStarts.size && wordStarts[at]

    fun firstWord(): Int = wordStarts.indexOf(true)

    /** True where a word that reaches [end] is over. */
    fun endsWord(end: Int) = end >= text.length || wordStarts[end] || !isAlphanumeric(text[end])
}

internal fun isAlphanumeric(c: Int): Boolean = Character.isLetter(c) || isNumber(c)

internal fun isAlphanumeric(c: Char): Boolean = isAlphanumeric(c.code)

internal fun isNumber(c: Int): Boolean = when (Character.getType(c).toByte()) {
    Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
    else -> false
}

/** Emoji and other symbols can be searched for, so they start words too. */
internal fun isSymbol(c: Int): Boolean = Character.getType(c).toByte() == Character.OTHER_SYMBOL

private fun isMark(c: Int): Boolean = when (Character.getType(c).toByte()) {
    Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> c !in 0xFE00..0xFE0F && c !in 0xE0100..0xE01EF
    else -> false
}

/** Thai, Lao, Myanmar and Khmer have no spaces, so a letter after a mark stays their only word start. */
private fun isSpaceless(c: Int) = c in 0x0E00..0x0EFF || c in 0x1000..0x109F || c in 0x1780..0x17FF

/** Chinese and Japanese text has no spaces, so each ideograph or kana starts a word. */
private fun isCjk(c: Int) = c in 0x3040..0x30FF || c in 0x3400..0x4DBF || c in 0x4E00..0x9FFF || c in 0xF900..0xFAFF

private fun foldCharacter(c: Char): String {
    val bare = Normalizer.normalize(c.toString(), Normalizer.Form.NFKD).filterNot {
        val t = Character.getType(it).toByte()
        t == Character.NON_SPACING_MARK || t == Character.COMBINING_SPACING_MARK || t == Character.ENCLOSING_MARK
    }
    return bare.lowercase(Locale.ROOT).replace('ς', 'σ').replace('‘', '\'').replace('’', '\'')
}

/** A letter that folds to more or less than one unit ("ß") stays as it is, so offsets still read from the source. */
internal fun foldInPlace(text: String): String {
    val out = StringBuilder(text.length)
    for (c in text) {
        val folded = if (c.code < 0x80) null else foldCharacter(c)
        out.append(if (folded != null && folded.length == 1) folded[0] else c)
    }
    return out.toString().lowercase(Locale.ROOT)
}

/** "ताब" is not a word in "किताब": the vowel sign continues the letter before it. */
private fun continuesWord(previous: Int, c: Int): Boolean =
    isAlphanumeric(previous) || isMark(previous) && isAlphanumeric(c) && !isSpaceless(c)

/** Whether [c] starts a word after [previous] and [beforePrevious]; -1 stands for no character. */
private fun isWordStart(beforePrevious: Int, previous: Int, c: Int, next: Int): Boolean {
    if (!isAlphanumeric(c) && !isSymbol(c)) return false
    // "Julius's": a possessive or contraction does not start a word.
    val apostrophe = previous == '\''.code || previous == '’'.code
    if (apostrophe && beforePrevious >= 0 && isAlphanumeric(beforePrevious)) return false
    return previous < 0 || !continuesWord(previous, c) || changesShape(previous, c, next) || isCjk(c)
}

/** camelCase, the last capital of an acronym ("JSONSchema"), and where letters meet digits. */
private fun changesShape(previous: Int, c: Int, next: Int): Boolean =
    isLower(previous) && isUpper(c) ||
        isUpper(previous) && isUpper(c) && next >= 0 && isLower(next) ||
        isNumber(previous) != isNumber(c)

private fun isLower(c: Int) = Character.getType(c).toByte() == Character.LOWERCASE_LETTER

private fun isUpper(c: Int) = Character.getType(c).toByte() == Character.UPPERCASE_LETTER

internal fun foldSearchField(source: String): SearchField {
    val starts = BooleanArray(source.length)
    val points = source.codePoints().toArray()
    var at = 0
    for (i in points.indices) {
        starts[at] = isWordStart(points.getOrElse(i - 2) { -1 }, points.getOrElse(i - 1) { -1 }, points[i], points.getOrElse(i + 1) { -1 })
        at += Character.charCount(points[i])
    }
    return SearchField(foldInPlace(source), starts)
}

private const val QUOTES = "\"'`“”‘’"
private const val DOUBLE_QUOTES = "\"“”"

/** Without the quotes and spaces around a query, so its words never start or end with a quote. */
private fun unwrapQuery(query: String): String = query.trim { it in QUOTES || isSpace(it) }

private fun isSpace(c: Char) = c.isWhitespace() || c == '\uFEFF'

/** Double quotes around the whole query ask for its words together, as typed. */
private fun isExactQuery(query: String): Boolean {
    val t = query.trim { isSpace(it) }
    return t.length > 2 && t.first() in DOUBLE_QUOTES && t.last() in DOUBLE_QUOTES
}

private fun foldWords(text: String): String =
    foldInPlace(Normalizer.normalize(text, Normalizer.Form.NFC)).split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")

/** Folded, whitespace-collapsed query; empty when there is nothing to match. An exact query keeps straight quotes. */
fun foldSearchQuery(query: String): String {
    val words = foldWords(unwrapQuery(query))
    return if (words.isNotEmpty() && isExactQuery(query)) "\"$words\"" else words
}

/** The words of a folded exact query, or null when the query is not exact. */
internal fun exactPhrase(query: String): String? =
    if (query.length > 2 && query[0] == '"' && query.endsWith('"')) query.substring(1, query.length - 1) else null
