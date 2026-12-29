// Ported from T3 Code packages/shared/src/paletteSearch.ts (messageSearchTokens, findSearchTokenRanges, makeInteriorHexHitCheck)
// at bd8b92385 (MIT, see NOTICE). Kana with separate voicing marks are not read as one letter here.
package dev.terncode.feature.inbox.search

/** Where the words of a query stand in a message's snippet, whatever their case and accents. */
internal object SnippetMarks {
    /** Accents written apart from their letter: they belong to the word. */
    private const val ACCENTS = "[\\u0300-\\u036f]*"

    /** The most room between two words of a quoted phrase. */
    private const val GAP = "\\s{1,16}"
    private const val LONG = 3
    private const val ANYWHERE = 4
    private val HEX = Regex("(?=[a-f]*\\d)[0-9a-f]{7,}")

    fun of(text: String, query: String): List<SearchRange> {
        if (text.isEmpty()) return emptyList()
        val folded = foldSearchQuery(query)
        val phrase = exactPhrase(folded)
        val words = (phrase ?: folded).split(' ').map(::bare).filter { it.isNotEmpty() }
        val field = foldSearchField(text)
        // Quoted words count only where they stand together, as typed.
        if (phrase != null && words.size > 1) return hits(field.text, words.joinToString(GAP, transform = ::pattern)).filter { isWhole(field, it) }
        val found = words.filter(::isLong).distinct().flatMap { word ->
            // A short word counts only where a word begins; one that opens with a sign brings its own beginning.
            val anywhere = word.length >= ANYWHERE || !isAlphanumeric(word[0]) && !isSymbol(word.codePointAt(0))
            hits(field.text, pattern(word)).filter { r -> (if (phrase != null) isWhole(field, r) else anywhere || field.startsWord(r.start)) && !isInsideHash(field.text, r) }
        }
        return mergeRanges(found.sortedBy { it.start })
    }

    private fun bare(word: String) = word.filter { it !in '\u0300'..'\u036f' }

    /** Two letters of Chinese or Japanese say as much as three others. */
    private fun isLong(word: String): Boolean = word.codePointCount(0, word.length) >= LONG || word.length == 2 && word.any { Character.isIdeographic(it.code) || it in '\u3040'..'\u30ff' }

    private fun pattern(word: String): String = buildString {
        var at = 0
        while (at < word.length) {
            val n = Character.charCount(word.codePointAt(at))
            append(Regex.escape(word.substring(at, at + n)))
            if (isAlphanumeric(word.codePointAt(at))) append(ACCENTS)
            at += n
        }
    }

    private fun hits(text: String, pattern: String): List<SearchRange> = Regex(pattern).findAll(text).map { SearchRange(it.range.first, it.range.last + 1) }.toList()

    private fun isWhole(field: SearchField, r: SearchRange) = (field.startsWord(r.start) || !isAlphanumeric(field.text[r.start])) && field.endsWord(r.end)

    /** "cafe" in "7cafe52bb8" is no word; the beginning of a commit is what somebody pasted. */
    private fun isInsideHash(text: String, r: SearchRange): Boolean {
        if (r.start == 0 || !isAlphanumeric(text[r.start - 1])) return false
        var from = r.start
        while (from > 0 && isAlphanumeric(text[from - 1])) from--
        var to = r.end
        while (to < text.length && isAlphanumeric(text[to])) to++
        return HEX.matches(text.substring(from, to))
    }
}
