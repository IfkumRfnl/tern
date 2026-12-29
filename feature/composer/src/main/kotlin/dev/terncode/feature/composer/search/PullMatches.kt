// Ported from T3 Code packages/shared/src/composerPullRequestMatches.ts (filterComposerPullRequestMatches,
// withLinkedComposerPullRequestsFirst) and pullRequestComposerTrigger.ts (foldPullRequestCompletionSearch), with the word rule
// of apps/mobile/src/state/queries.ts (useComposerPullRequestSearch) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.search

import java.text.Normalizer
import java.util.Locale

/** Folds text for a `#` search: NFC, lower case, final sigma as sigma, no dot from a dotted capital I. */
fun foldPullSearch(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT).replace("i̇", "i"), Normalizer.Form.NFC).replace('ς', 'σ')

private fun same(a: String, b: String) = a.trim().lowercase(Locale.ROOT) == b.trim().lowercase(Locale.ROOT)

/**
 * The pull requests a `#` word offers, best first. Only the project's [repository] is searched, as T3 does; the thread's own
 * pull requests ([linked]) come first, whatever their repository. A number ranks the one of that number first, then the
 * linked ones, then the newest; words must all stand in the title or the branches. A null [repository] offers only [linked].
 */
fun pullMatches(
    entries: List<Suggestion.Pull>, query: String, repository: String? = null, linked: List<Suggestion.Pull> = emptyList(), limit: Int = MOST_PULLS,
): List<Suggestion.Pull> {
    val mine = if (repository == null) emptyList() else entries.filter { same(it.repository, repository) }
    if (query.all { it.isDigit() }) return byNumber(mine, linked, query, limit)
    val words = foldPullSearch(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    val unique = LinkedHashMap<String, Suggestion.Pull>()
    mine.filter { p -> foldPullSearch("${p.title} ${p.head} ${p.base}").let { t -> words.all { it in t } } }.forEach { unique.putIfAbsent(it.key, it) }
    return linkedFirst(unique.values.sortedByDescending { it.updatedAt }, linked, query, limit)
}

/** As filterComposerPullRequestMatches: a number is compared as one, so "0042" finds #42. */
private fun byNumber(mine: List<Suggestion.Pull>, linked: List<Suggestion.Pull>, query: String, limit: Int): List<Suggestion.Pull> {
    val number = query.toLongOrNull()
    val exact = { p: Suggestion.Pull -> number != null && p.number.toLong() == number }
    val matches = { p: Suggestion.Pull -> exact(p) || p.number.toString().contains(query) }
    val ownLinked = linked.filter(matches)
    val linkedKeys = ownLinked.mapTo(HashSet()) { it.key }
    val unique = LinkedHashMap<String, Suggestion.Pull>()
    (mine.filter(matches) + ownLinked).forEach { unique.putIfAbsent(it.key, it) }
    return unique.values.sortedWith(
        compareByDescending<Suggestion.Pull> { exact(it) }.thenByDescending { it.key in linkedKeys }.thenByDescending { it.updatedAt },
    ).take(limit)
}

/** As withLinkedComposerPullRequestsFirst: the thread's own that the words name, then the rest of [matches]. */
fun linkedFirst(matches: List<Suggestion.Pull>, linked: List<Suggestion.Pull>, query: String, limit: Int = MOST_PULLS): List<Suggestion.Pull> {
    val byKey = matches.associateBy { it.key }
    val words = foldPullSearch(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
    val first = linked.mapNotNull { l ->
        byKey[l.key] ?: l.takeIf { foldPullSearch("#${l.number} ${l.title} ${l.repository} ${l.head}").let { t -> words.all { it in t } } }
    }
    val keys = first.mapTo(HashSet()) { it.key }
    return (first + matches.filter { it.key !in keys }).take(limit)
}

private const val MOST_PULLS = 20
