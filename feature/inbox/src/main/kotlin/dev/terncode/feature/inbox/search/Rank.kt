// Ported from T3 Code 58a4e59 (MIT, see NOTICE): packages/shared/src/paletteSearch.ts, rankSearchGroups. Without picks.
package dev.terncode.feature.inbox.search

/** What ranking needs to know about a match. */
internal interface RankedMatch {
    val score: Double
    val quality: Double
    val wholeWords: Boolean
    val strong: Boolean
    val ranges: List<SearchRange>

    /** What the item's group ranks by. */
    val groupQuality: Double

    /** It is linked to the pull request or issue that the query names. */
    val linked: Boolean get() = false
}

internal class RankedItem<T, M : RankedMatch>(val item: T, val match: M)

/** One kind of result: its items and how one is scored. */
internal class RankGroup<T, M : RankedMatch>(val items: List<T>, val score: (T, typos: Boolean) -> M?) {
    fun rank(typos: Boolean): List<RankedItem<T, M>> {
        val out = ArrayList<RankedItem<T, M>>()
        for (i in items) score(i, typos)?.let { out += RankedItem(i, it) }
        return out
    }
}

/** Whole words and prefixes share a class so "Compact" does not lift settings over "Compaction". */
private fun matchClass(quality: Double): Int = when {
    quality >= WHOLE_NAME -> 3
    quality >= 0.7 -> 2
    quality >= 0.4 -> 1
    else -> 0
}

/**
 * Groups by the class of their best match, then in the order given; items by class, whole words, score. Typos are tried
 * only when nothing matches at a word start: they add noise beside real matches and cost per key.
 */
internal fun rankGroups(groups: List<RankGroup<*, *>>): List<Pair<RankGroup<*, *>, List<RankedItem<*, *>>>> {
    var ranked = groups.map { it to it.rank(false) }
    if (ranked.none { (_, items) -> items.any { it.match.strong } }) ranked = groups.map { it to it.rank(true) }
    return ranked
        .filter { (_, items) -> items.isNotEmpty() }
        .sortedByDescending { (_, items) -> items.maxOf { matchClass(it.match.groupQuality) } }
        .map { (group, items) -> group to items.sortedWith(ItemOrder) }
}

private val ItemOrder: Comparator<RankedItem<*, *>> =
    compareByDescending<RankedItem<*, *>> { it.match.linked }
        .thenByDescending { matchClass(it.match.quality) }
        .thenByDescending { it.match.wholeWords }
        .thenByDescending { it.match.score }

internal fun <T, M : RankedMatch> rankItems(items: List<T>, score: (T, Boolean) -> M?): List<T> {
    @Suppress("UNCHECKED_CAST")
    return rankGroups(listOf(RankGroup(items, score))).firstOrNull()?.second.orEmpty().map { it.item as T }
}
