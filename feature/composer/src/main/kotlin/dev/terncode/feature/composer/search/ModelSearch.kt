// Ported from T3 Code packages/client-runtime/src/modelSearch.ts and composerModelMentions.ts at 58a4e59 (MIT, see NOTICE);
// a model is found by its whole id as T3 does at 76143fe69 and 6c62554d0.
package dev.terncode.feature.composer.search

/** A model as the search sees it. The words are prepared once, so a keystroke only compares. */
class SearchableModel(
    val name: String,
    val driver: String,
    val provider: String,
    val slug: String? = null,
    val shortName: String? = null,
    val subProvider: String? = null,
    val favorite: Boolean = false,
) {
    private val all = listOf(name, shortName, subProvider, driver, provider)
    internal val fields: List<String> = buildList {
        add(normalized(name))
        if (!shortName.isNullOrEmpty()) add(normalized(shortName))
        if (!subProvider.isNullOrEmpty()) add(normalized(subProvider))
        add(normalized(driver))
        add(normalized(provider))
        add(normalized(all.filterNot { it.isNullOrEmpty() }.joinToString(" ")))
        if (!slug.isNullOrEmpty()) add(normalized(slug))
    }
    internal val wholeName = normalized(name).replace(Spaces, " ")
    internal val wholeShort = normalized(shortName.orEmpty()).replace(Spaces, " ")
    internal val wholeSlug = normalized(slug.orEmpty()).replace(Spaces, " ")

    /** Where a mention looks; an absent part leaves its space, as in T3. */
    internal val haystack = listOf(name, shortName, slug, subProvider, driver, provider).joinToString(" ") { it.orEmpty() }.lowercase(java.util.Locale.ROOT)
}

private val Spaces = Regex("\\s+")
private const val FAVORITE_BOOST = 24
private const val EXACT_NAME = -1000
private const val FUZZY_FROM = 3

internal fun scoreModel(model: SearchableModel, query: String): Int? {
    val tokens = normalized(query).split(Spaces).filter { it.isNotEmpty() }
    if (tokens.isEmpty()) return 0
    val whole = tokens.joinToString(" ")
    if (whole == model.wholeName || whole == model.wholeShort || whole == model.wholeSlug) return EXACT_NAME
    var score = 0
    for (token in tokens) score += bestField(model, token) ?: return null
    return if (model.favorite) score - FAVORITE_BOOST else score
}

private fun bestField(model: SearchableModel, token: String): Int? {
    var best: Int? = null
    model.fields.forEachIndexed { i, field ->
        val base = i * 10
        val fuzzy = if (token.length >= FUZZY_FROM) base + 100 else null
        val bases = MatchBases(base, base + 2, base + 4, base + 6, fuzzy, ignorePosition = true)
        val score = scoreMatch(field, token, bases)
        if (score != null && (best == null || score < best)) best = score
    }
    return best
}

/** Best first; favourites win a tie, then the catalog's order. */
fun <T> rankModels(items: List<T>, query: String, searchable: (T) -> SearchableModel): List<T> {
    class Hit(val item: T, val score: Int, val favorite: Boolean)

    val hits = items.mapNotNull { item ->
        val s = searchable(item)
        scoreModel(s, query)?.let { Hit(item, it, s.favorite) }
    }
    return hits.sortedWith(compareBy({ it.score }, { !it.favorite })).map { it.item }
}

private const val MENTIONS = 8

/** Mentions cannot hold spaces, so `:`, `/` and `-` split words. One letter would push files out of the menu. */
private fun mentionQueries(query: String): List<String> {
    val spaced = query.replace(Regex("[:/]+"), " ").trim()
    val unhyphenated = spaced.replace(Regex("-+"), " ").trim()
    if (unhyphenated.replace(Spaces, "").length < 2) return emptyList()
    return if (unhyphenated == spaced) listOf(spaced) else listOf(spaced, unhyphenated)
}

/** The models matching an `@` mention, best first. Every word must start a word of the model's names. */
fun <T> rankModelMentions(items: List<T>, query: String, searchable: (T) -> SearchableModel): List<T> {
    for (words in mentionQueries(query)) {
        val tokens = words.lowercase(java.util.Locale.ROOT).split(Spaces)
            .map { Regex("(?:^|[^\\p{L}\\p{N}])" + Regex.escape(it)) }
        val literal = items.filter { item -> tokens.all { it.containsMatchIn(searchable(item).haystack) } }
        val ranked = rankModels(literal, words, searchable)
        if (ranked.isNotEmpty()) return ranked.take(MENTIONS)
    }
    return emptyList()
}

/** What the agent reads. No `@`, which would be a file. */
fun modelMention(instanceId: String, model: String): String = "model:$instanceId/$model"
