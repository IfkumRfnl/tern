// Ported from T3 Code 58a4e59 (MIT, see NOTICE): packages/shared/src/paletteSearch.ts, matchToken and its helpers.
package dev.terncode.feature.inbox.search

import kotlin.math.abs

internal const val WHOLE_WORD = 1.0

/** The bonus for a field equal to the whole query lifts a whole word to this. */
internal const val WHOLE_NAME = 1.5
internal const val MID_WORD = 0.3
private const val TYPO = 0.45

/** Whole words typed together are exact: with typos and above mid-word hits, below a match at a word start. */
private const val JOINED_WORDS = 0.6

/** [letters] are the separate ranges of words typed together. */
internal class TokenMatch(val score: Double, val start: Int, val end: Int, val letters: List<SearchRange>? = null) {
    val ranges: List<SearchRange> get() = letters ?: listOf(SearchRange(start, end))
}

/** How a token may match in one field. */
internal class TokenRules(val typos: Boolean, val primary: Boolean, val midWord: Boolean)

/**
 * Mid-word hits need four or more characters and [TokenRules.midWord], so "del" does not find "model". Typos keep the
 * first letter except for swaps; short tokens allow fewer edits. Numbers never match with a typo.
 */
internal fun matchToken(field: SearchField, token: String, rules: TokenRules): TokenMatch? {
    if (token.isEmpty()) return null
    val best = plainMatch(field, token, rules.midWord)
    if (best != null && best.score == WHOLE_WORD) return best
    // Joined words count without the typo pass: a strong match elsewhere must not hide "VS Code" for "vscode".
    if ((best == null || best.score <= MID_WORD) && rules.primary) {
        matchJoinedWords(field, token)?.let { return it }
    }
    if (best != null && best.score > MID_WORD || !rules.typos || token.length < 3) return best
    return typoMatch(field, token) ?: best
}

private fun plainMatch(field: SearchField, token: String, midWord: Boolean): TokenMatch? {
    val text = field.text
    // A token that opens with punctuation (".ts") brings its own boundary.
    val ownBoundary = !isAlphanumeric(token[0]) && !isSymbol(token[0].code)
    var best: TokenMatch? = null
    var at = text.indexOf(token)
    while (at >= 0) {
        val end = at + token.length
        if (field.wordStarts[at] || ownBoundary) {
            // Whole when the match ends where a word ends: "t3c" is a prefix of "t3code".
            val score = if (field.endsWord(end)) WHOLE_WORD else 0.7 + 0.2 * token.length / (runEnd(text, end) - at)
            if (best == null || score > best.score) best = TokenMatch(score, at, end)
            if (score == WHOLE_WORD) return best
        } else if (midWord && token.length >= 4 && best == null) {
            best = TokenMatch(MID_WORD, at, end)
        }
        at = text.indexOf(token, at + 1)
    }
    return best
}

private fun runEnd(text: String, from: Int): Int {
    var end = from
    while (end < text.length && isAlphanumeric(text[end])) end++
    return end
}

private fun typoMatch(field: SearchField, token: String): TokenMatch? {
    // Numbers skip typos to keep pull requests distinct. Words with digits ("t3code") do not.
    if (token.codePoints().noneMatch { Character.isLetter(it) }) return null
    // Short tokens forgive a swapped pair or one missing letter; any other edit of them matches too much.
    val short = token.length <= 4
    // The same length first, so "githbu" highlights all of "GitHub".
    val lengths = if (short) intArrayOf(token.length, token.length + 1) else intArrayOf(token.length, token.length - 1, token.length + 1)
    for (at in field.text.indices) {
        if (!field.wordStarts[at] || !keepsFirstLetter(field.text, at, token)) continue
        // The whole run, across camelCase joins: "githbu" is "GitHub".
        val word = field.text.substring(at, runEnd(field.text, at + 1))
        for (n in lengths) {
            if (n <= word.length && withinOneEdit(token, word.substring(0, n), short && n == token.length)) {
                return TokenMatch(TYPO, at, at + n)
            }
        }
    }
    return null
}

/** People rarely mistype the first letter, unless it swaps the first two of a longer word. */
private fun keepsFirstLetter(text: String, at: Int, token: String): Boolean =
    text[at] == token[0] || token.length > 3 && text[at] == token[1] && text.getOrNull(at + 1) == token[0]

/** One substitution, insertion, deletion, or swap of neighbours; with [swapOnly], only a swap. */
internal fun withinOneEdit(left: String, right: String, swapOnly: Boolean): Boolean {
    if (abs(left.length - right.length) > (if (swapOnly) 0 else 1)) return false
    var i = 0
    while (i < left.length && i < right.length && left[i] == right[i]) i++
    val a = left.substring(i)
    val b = right.substring(i)
    val swapped = a.length > 1 && b.length > 1 && a[0] == b[1] && a[1] == b[0] && a.substring(2) == b.substring(2)
    if (swapOnly || swapped) return swapped
    return a == b || a.drop(1) == b.drop(1) || a.drop(1) == b || a == b.drop(1)
}

private fun wordEnd(field: SearchField, at: Int): Int {
    var end = at + 1
    while (end < field.text.length && !field.wordStarts[end] && isAlphanumeric(field.text[end])) end++
    return end
}

/**
 * Short words followed by a short prefix are noise inside a title ("inth" in "in thread"). Allowed at its start
 * ("t3co"), before three letters ("gomod"), or a whole word ("vscode").
 */
private fun matchJoinedWords(field: SearchField, token: String): TokenMatch? {
    var start = field.text.indexOf(token[0])
    while (start >= 0) {
        if (field.wordStarts[start]) {
            val runs = joinedRuns(field, token, start)
            if (runs != null && soundRuns(field, runs)) return TokenMatch(JOINED_WORDS, start, runs.last().end, runs)
        }
        start = field.text.indexOf(token[0], start + 1)
    }
    return null
}

/** Word by word from [start] until the token is used up; null when it is not. */
private fun joinedRuns(field: SearchField, token: String, start: Int): List<SearchRange>? {
    val text = field.text
    val runs = ArrayList<SearchRange>(3)
    var at = start
    var rest = token
    while (rest.isNotEmpty() && at < text.length) {
        val end = wordEnd(field, at)
        if (rest.length <= end - at && text.startsWith(rest, at)) {
            runs += SearchRange(at, at + rest.length)
            rest = ""
        } else if (rest.startsWith(text.substring(at, end))) {
            runs += SearchRange(at, end)
            rest = rest.substring(end - at)
            at = end
            while (at < text.length && !field.wordStarts[at]) at++
        } else {
            return null
        }
    }
    return runs.takeIf { rest.isEmpty() && it.size >= 2 }
}

private fun soundRuns(field: SearchField, runs: List<SearchRange>): Boolean {
    val last = runs.last()
    return last.end == wordEnd(field, last.start) ||
        last.end - last.start >= 3 ||
        runs.first().start == field.firstWord() ||
        runs.dropLast(1).all { it.end - it.start >= 3 }
}
