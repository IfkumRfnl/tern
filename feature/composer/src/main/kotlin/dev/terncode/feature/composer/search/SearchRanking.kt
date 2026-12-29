// Ported from T3 Code packages/shared/src/searchRanking.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.composer.search

import java.util.Locale

/** Lower is better. Null means no match. A base left out means that kind of match does not count. */
internal class MatchBases(
    val exact: Int,
    val prefix: Int,
    val boundary: Int,
    val includes: Int,
    val fuzzy: Int? = null,
    val markers: String = " -_/",
    /** Where in the value it matches, and how long the value is, makes no difference. */
    val ignorePosition: Boolean = false,
)

internal fun normalized(s: String): String = folded(s.trim())

private const val LATIN = "øđðłæœßþħıŋŧ"
private val PLAIN = listOf("o", "d", "d", "l", "ae", "oe", "ss", "th", "h", "i", "n", "t")
private val Accents = Regex("[\u0300-\u036f]")

/** Lower case, accents off, so `resume` finds `Résumé` (T3 `foldSearchText`, packages/shared/src/path.ts at bd8b92385). */
internal fun folded(s: String): String {
    val low = s.lowercase(Locale.ROOT)
    if (low.all { it.code < 128 }) return low
    val open = Accents.replace(java.text.Normalizer.normalize(low, java.text.Normalizer.Form.NFKD), "")
    return buildString { for (c in open) LATIN.indexOf(c).let { if (it >= 0) append(PLAIN[it]) else append(if (c == 'ς') 'σ' else if (c == '\u2018' || c == '\u2019') '\'' else c) } }
}

/** [value] and [query] must already be [normalized]. */
internal fun scoreMatch(value: String, query: String, bases: MatchBases): Int? {
    if (value.isEmpty() || query.isEmpty()) return null
    if (value == query) return bases.exact
    val penalty = if (bases.ignorePosition) 0 else minOf(64, maxOf(0, value.length - query.length))
    fun at(index: Int) = if (bases.ignorePosition) 0 else index * 2
    if (value.startsWith(query)) return bases.prefix + penalty
    val boundary = boundaryIndex(value, query, bases.markers)
    if (boundary >= 0) return bases.boundary + at(boundary) + penalty
    val inside = value.indexOf(query)
    if (inside >= 0) return bases.includes + at(inside) + penalty
    return bases.fuzzy?.let { base -> scoreSubsequence(value, query, bases.ignorePosition)?.let { base + it } }
}

private fun boundaryIndex(value: String, query: String, markers: String): Int {
    var i = value.indexOf(query)
    while (i >= 0) {
        if (i > 0 && value[i - 1] in markers) return i
        i = value.indexOf(query, i + 1)
    }
    return -1
}

internal fun scoreSubsequence(value: String, query: String, ignorePosition: Boolean = false): Int? {
    if (query.isEmpty()) return 0
    var q = 0
    var first = -1
    var previous = -1
    var gaps = 0
    var i = 0
    while (i < value.length) {
        val c = value.codePointAt(i)
        val step = Character.charCount(c)
        if (c == query.codePointAt(q)) {
            if (first < 0) first = i
            if (previous >= 0) gaps += i - previous - 1
            previous = i + step - 1
            q += step
            if (q == query.length) {
                val span = previous - first + 1 - query.length
                val tight = gaps * 3 + span
                return if (ignorePosition) tight else first * 2 + tight + minOf(64, value.length - query.length)
            }
        }
        i += step
    }
    return null
}
