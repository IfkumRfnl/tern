// Ported from T3 Code 58a4e59 (MIT, see NOTICE): packages/shared/src/paletteSearch.ts, matchSearchFields and
// matchExactPhrase.
package dev.terncode.feature.inbox.search

/** What kind of field it is, beside its weight. */
internal enum class FieldKind {
    /** A name. */
    Name,

    /** A thread title: a token of four or more letters may match inside a word. */
    Title,

    /** Where the thread lives: it helps a match, but never makes it strong. */
    Context,

    /** A hidden keyword: only a match at a word start counts, without typos. */
    Keyword,

    /** As [Keyword], and only a whole word counts (a short query). */
    WholeKeyword,
}

internal class WeightedField(val value: String, val weight: Double, val kind: FieldKind = FieldKind.Name) {
    /** Folded on first use, once for all keystrokes. */
    val prepared: SearchField by lazy(LazyThreadSafetyMode.NONE) { foldSearchField(value) }

    val lowest: Double get() = when (kind) {
        FieldKind.WholeKeyword -> WHOLE_WORD
        FieldKind.Keyword -> 0.7
        else -> 0.0
    }
    val hidden: Boolean get() = kind == FieldKind.Keyword || kind == FieldKind.WholeKeyword
}

/** [quality] runs from 0.3 (inside a word) to 1.5 (exact title). [strong]: every token matched at a word start. */
internal class FieldsMatch(
    val quality: Double,
    /** Every token that is not filler has three or more characters and matched a whole word at full weight. */
    val wholeWords: Boolean,
    val strong: Boolean,
    /** Source ranges in the first field. */
    val ranges: List<SearchRange>,
    /** Only the project's or the machine's name matched. */
    val contextOnly: Boolean = false,
)

internal val FillerWords = setOf("a", "an", "and", "for", "in", "of", "on", "the", "to", "with")

/** A folded query and its tokens. A phrase-style query carries filler words a name may leave out. */
internal class Query(val text: String) {
    val phrase: String? = exactPhrase(text)
    val tokens: List<String> = text.split(' ').filter { it.isNotEmpty() }
    val fillerOptional: Boolean = tokens.any { it !in FillerWords }
}

/** The start of a picked query and a whole-word token count from three letters. */
private const val WHOLE_MIN = 3

/**
 * Every query token must match some field. Quality is the mean of each token's best weighted match, plus a bonus when
 * the first field holds the whole query as a phrase or equals it.
 */
internal fun matchFields(query: Query, fields: List<WeightedField>, typos: Boolean): FieldsMatch? {
    if (query.text.isEmpty()) return null
    query.phrase?.let { return matchExactPhrase(it, fields) }
    if (query.tokens.isEmpty()) return null
    val primary = fields.firstOrNull()?.takeIf { it.value.isNotEmpty() }
    val sum = TokenSum(query, fields, primary, typos)
    for (token in query.tokens) if (!sum.add(token)) return null
    return sum.result()
}

private class TokenSum(val query: Query, val fields: List<WeightedField>, val primary: WeightedField?, val typos: Boolean) {
    private val ranges = ArrayList<SearchRange>()
    private var total = 0.0
    private var counted = 0
    private var notWhole = false
    private var strong = true
    private var contextOnly = true
    private var inContent = false

    private var best = 0.0
    private var atWordStart = false
    private var bestPrimary: TokenMatch? = null

    /** False when the token matches nothing and is needed. */
    fun add(token: String): Boolean {
        best = 0.0
        atWordStart = false
        bestPrimary = null
        inContent = false
        for (field in fields) look(token, field)
        if (best == 0.0) return query.fillerOptional && token in FillerWords
        strong = strong && atWordStart
        if (inContent && !(query.fillerOptional && token in FillerWords)) contextOnly = false
        bestPrimary?.let { ranges += it.ranges }
        total += best
        counted++
        // Optional filler never decides the whole-word tier; a query of only filler never earns it.
        notWhole = notWhole || if (token in FillerWords) !query.fillerOptional else token.length < WHOLE_MIN || best < WHOLE_WORD
        return true
    }

    private fun look(token: String, field: WeightedField) {
        if (field.value.isEmpty()) return
        val isPrimary = field === primary
        if (best >= field.weight && !isPrimary && atWordStart) return
        val rules = TokenRules(typos && !field.hidden, isPrimary, field.kind == FieldKind.Title)
        val match = matchToken(field.prepared, token, rules) ?: return
        if (match.score < field.lowest) return
        if (isPrimary) bestPrimary = match
        if (field.kind != FieldKind.Context) {
            inContent = true
            if (match.score >= 0.7) atWordStart = true
        }
        best = maxOf(best, match.score * field.weight)
    }

    fun result(): FieldsMatch {
        var quality = total / counted
        val name = primary?.prepared?.text
        if (name != null) {
            if (name == query.text) quality += WHOLE_NAME - WHOLE_WORD
            else if (query.tokens.size > 1 && query.text in name) quality += 0.25
        }
        return FieldsMatch(quality, !notWhole, strong, mergeRanges(ranges), contextOnly)
    }
}

/** An exact query: one field must hold its words together as typed, as whole words. */
private fun matchExactPhrase(phrase: String, fields: List<WeightedField>): FieldsMatch? {
    val words = phrase.split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty()) return null
    var best = 0.0
    var first: SearchRange? = null
    var contextOnly = true
    fields.forEachIndexed { i, field ->
        val range = if (field.value.isEmpty()) null else findWholePhrase(field.prepared, words)
        if (range != null) {
            best = maxOf(best, field.weight)
            if (field.kind != FieldKind.Context) contextOnly = false
            if (i == 0) first = range
        }
    }
    if (best == 0.0) return null
    val found = first
    val wholeName = found != null && found.start == 0 && found.end == fields[0].prepared.text.length
    val bonus = if (wholeName) WHOLE_NAME - WHOLE_WORD else if (found != null && words.size > 1) 0.25 else 0.0
    return FieldsMatch(best + bonus, best >= WHOLE_WORD, true, listOfNotNull(found), contextOnly)
}

/** Where [words] sit side by side as whole words, whatever whitespace is between them. */
private fun findWholePhrase(field: SearchField, words: List<String>): SearchRange? {
    val text = field.text
    val first = words[0]
    val ownBoundary = !isAlphanumeric(first[0]) && !isSymbol(first[0].code)
    var start = text.indexOf(first)
    while (start >= 0) {
        if (field.wordStarts[start] || ownBoundary) {
            val end = phraseEnd(text, words, start + first.length)
            if (end >= 0 && field.endsWord(end)) return SearchRange(start, end)
        }
        start = text.indexOf(first, start + 1)
    }
    return null
}

private fun phraseEnd(text: String, words: List<String>, from: Int): Int {
    var end = from
    for (i in 1 until words.size) {
        var next = end
        while (next < text.length && text[next].isWhitespace()) next++
        if (next == end || !text.startsWith(words[i], next)) return -1
        end = next + words[i].length
    }
    return end
}

/** Sorted, with overlapping ranges joined. */
internal fun mergeRanges(ranges: List<SearchRange>): List<SearchRange> {
    if (ranges.size < 2) return ranges
    val merged = ArrayList<SearchRange>(ranges.size)
    for (r in ranges.sortedBy { it.start }) {
        val last = merged.lastOrNull()
        if (last != null && r.start <= last.end) merged[merged.size - 1] = SearchRange(last.start, maxOf(last.end, r.end)) else merged += r
    }
    return merged
}
