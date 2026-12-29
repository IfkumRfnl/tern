// Ported from T3 Code 58a4e59 (MIT, see NOTICE): packages/shared/src/paletteSearch.ts, scoreThreadSearch, matchHint and
// scoreSearchTerms. Left out: picks, pull request links. Opens (threadUsageBoost) from 678a906e; linkedItemHint and
// contextOnly from bd8b92385.
package dev.terncode.feature.inbox.search

import dev.terncode.feature.inbox.model.RowOpens
import kotlin.math.log2
import kotlin.math.pow

/** What a thread is found by. Built once per row; its fields fold on first use. */
internal class ThreadSubject(
    val id: String,
    val title: String,
    val branch: String? = null,
    val projectTitle: String? = null,
    /** Only set with two or more environments; it tells same-named threads apart. */
    val environmentLabel: String? = null,
    val pulls: List<SubjectPull> = emptyList(),
    /** The key of its one linked issue: `#41`, `ENG-12`. */
    val issue: String? = null,
    /** Latest activity, in epoch ms. */
    val activityAt: Long = 0,
    val opens: RowOpens? = null,
) {
    val fields: List<WeightedField> by lazy(LazyThreadSafetyMode.NONE) { listFields() }

    private fun listFields(): List<WeightedField> = buildList {
        add(WeightedField(title, 1.0, FieldKind.Title))
        for (p in pulls) {
            add(WeightedField("#${p.number}", 1.0))
            if (p.title.isNotEmpty()) add(WeightedField(p.title, 0.5))
        }
        searchableBranch(branch)?.let { add(WeightedField(it, 0.6)) }
        if (!projectTitle.isNullOrEmpty()) add(WeightedField(projectTitle, 0.25, FieldKind.Context))
        if (!environmentLabel.isNullOrEmpty()) add(WeightedField(environmentLabel, 0.25, FieldKind.Context))
    }
}

internal class SubjectPull(val number: Int, val title: String = "")

/** Why a thread matched when its title shows no match. */
data class MatchHint(val label: String, val text: String, val ranges: List<SearchRange>)

internal class ThreadMatch(
    override val score: Double,
    override val quality: Double,
    override val wholeWords: Boolean,
    override val strong: Boolean,
    override val ranges: List<SearchRange>,
    override val groupQuality: Double,
    private val explain: (() -> MatchHint?)?,
    override val linked: Boolean = false,
    /** Only its project's or machine's name matched. */
    val contextOnly: Boolean = false,
) : RankedMatch {
    /** Built on demand, so only the rows shown pay for it. */
    fun hint(): MatchHint? = explain?.invoke()
}

private const val DAY_MS = 24 * 60 * 60 * 1000.0

/** Activity recency halves every two weeks. */
private const val HALF_LIFE_MS = 14 * DAY_MS

/** Use reorders matches of about the same quality but never lifts a mid-word hit over a whole word. */
private const val USE_BOOST_LIMIT = 2.5
private const val REFERENCE_PREFIX_MIN = 8

private val WorktreePrefix = Regex("^(?:(?:t3|t3code)/(?=\\S)|t3-(?=[0-9a-f]{8}$))")
private val FlatPrefix = Regex("(^| )t3-(?=[0-9a-f]{1,8}(?: |$))")
private val PullPrefix = Regex("^(?:pr|pull request|pull)\\s*(?=#?\\d)")
private val HashPrefix = Regex("^#\\s*")

/** Most threads' branches start with the app's own worktree prefix, so "t3 connect" would match nearly every thread. */
private fun searchableBranch(branch: String?): String? = if (branch.isNullOrEmpty()) null else WorktreePrefix.replaceFirst(branch, "")

/** The folded query, and the one the fields are searched with: without pull request and worktree prefixes. */
internal class ThreadQuery(val folded: String) {
    val fields = Query(fieldQuery(folded))
    val reference: String = exactPhrase(folded) ?: folded
    val linked: LinkedQuery? = LinkedQuery.of(reference)

    private fun fieldQuery(folded: String): String {
        val phrase = exactPhrase(folded)
        var s = PullPrefix.replaceFirst(phrase ?: folded, "")
        s = HashPrefix.replaceFirst(s, "")
        s = WorktreePrefix.replaceFirst(s, "")
        s = FlatPrefix.replace(s, "$1")
        return if (phrase == null || s.isEmpty()) s else "\"$s\""
    }
}

/** What a query names when it is a pull request or an issue as a whole: `12`, `#12`, `pr 12`, `issue 12`, `ENG-12`. */
internal class LinkedQuery private constructor(private val kind: String?, private val key: String) {
    fun hint(thread: ThreadSubject): MatchHint? {
        if (kind != "issue") thread.pulls.firstOrNull { it.number.toString() == key }?.let { p ->
            val name = "#${p.number}"
            return MatchHint("PR", if (p.title.isEmpty()) name else "$name ${p.title}", listOf(SearchRange(0, name.length)))
        }
        val issue = thread.issue ?: return null
        return if (kind != "pr" && issue.lowercase().removePrefix("#") == key) MatchHint("Issue", issue, listOf(SearchRange(0, issue.length))) else null
    }

    companion object {
        private val Number = Regex("^(?:(pr|pull request|pull|issue)\\s*)?#?\\s*(\\d+)$")
        private val Key = Regex("^[a-z][a-z0-9_]*-\\d+$")

        fun of(folded: String): LinkedQuery? {
            val query = folded.trim()
            Number.matchEntire(query)?.let { m -> return LinkedQuery(m.groupValues[1].ifEmpty { null }?.let { if (it == "issue") it else "pr" }, m.groupValues[2]) }
            return if (Key.matches(query)) LinkedQuery("issue", query) else null
        }
    }
}

/**
 * Titles and pull request numbers count fully, pull request titles and branches less, project and environment names
 * least. Null when the thread does not match.
 */
internal fun scoreThread(query: ThreadQuery, thread: ThreadSubject, now: Long, typos: Boolean): ThreadMatch? {
    val inFields = matchFields(query.fields, thread.fields, typos)
    val linked = query.linked?.hint(thread)
    val match = if (linked != null) FieldsMatch(WHOLE_NAME, wholeWords = true, strong = true, inFields?.ranges.orEmpty())
    else inFields ?: matchReference(query.reference, thread) ?: return null
    val shown = match.ranges.isNotEmpty()
    // With several words, a row that cannot say why it matched is a coincidence and is left out.
    val check = !shown && linked == null && inFields != null && ' ' in query.fields.text
    val checked = if (check) matchHint(query.fields.text, thread, typos) ?: return null else null
    val explain: (() -> MatchHint?)? = when {
        shown -> null
        linked != null -> ({ linked })
        inFields == null -> ({ MatchHint("ID or link", query.folded, emptyList()) })
        else -> ({ checked ?: matchHint(query.fields.text, thread, typos) })
    }
    return ThreadMatch(
        score = match.quality * usageBoost(thread, now),
        quality = match.quality,
        wholeWords = match.wholeWords,
        strong = match.strong,
        ranges = match.ranges,
        // A thread's whole title never lifts its group over a command or project of that name.
        groupQuality = minOf(match.quality, WHOLE_NAME - 0.01),
        explain = explain,
        linked = linked != null,
        contextOnly = linked == null && match.contextOnly,
    )
}

/** 1 for a stale, never-opened thread, about 2 for one active today, up to 2.5 for one opened often (T3 `threadUsageBoost`). */
internal fun usageBoost(thread: ThreadSubject, now: Long): Double {
    fun decay(at: Long) = 2.0.pow(-maxOf(0L, now - at) / HALF_LIFE_MS)
    val recency = if (thread.activityAt == 0L) 0.0 else decay(thread.activityAt)
    val opens = thread.opens?.let { it.score * decay(it.at) } ?: 0.0
    return minOf(USE_BOOST_LIMIT, 1 + recency + 0.5 * log2(1 + opens))
}

/** Ids have many word starts: they need a long prefix, or any long part containing a digit. */
private fun matchReference(query: String, thread: ThreadSubject): FieldsMatch? {
    if (query.length < REFERENCE_PREFIX_MIN || thread.id.isEmpty()) return null
    val id = thread.id.lowercase()
    val at = id.indexOf(query)
    // A number is never cut short.
    fun whole(text: String, end: Int) = end >= text.length || !isNumber(text[end].code)
    val hit = if (query.any { isNumber(it.code) }) {
        at != -1 && whole(id, at + query.length) || query.startsWith(id) && whole(query, id.length)
    } else {
        at == 0
    }
    return if (hit) FieldsMatch(0.6, wholeWords = false, strong = true, ranges = emptyList()) else null
}

/**
 * The field that explains the match: the first that holds the whole query, else, past the words the project or
 * environment holds, the first that holds the rest.
 */
private fun matchHint(query: String, thread: ThreadSubject, typos: Boolean): MatchHint? {
    val candidates = buildList {
        for (p in thread.pulls) add("PR" to if (p.title.isEmpty()) "#${p.number}" else "#${p.number} ${p.title}")
        searchableBranch(thread.branch)?.let { add("Branch" to it) }
        thread.projectTitle?.let { add("Project" to it) }
        thread.environmentLabel?.let { add("Environment" to it) }
    }
    fun holds(text: String, q: String) = matchFields(Query(q), listOf(WeightedField(text, 1.0)), typos)?.ranges
    fun hintFor(q: String): MatchHint? = candidates.firstNotNullOfOrNull { (label, text) ->
        if (text.isEmpty()) null else holds(text, q)?.let { MatchHint(label, text, it) }
    }
    hintFor(query)?.let { return it }
    val contexts = listOfNotNull(thread.projectTitle, thread.environmentLabel).filter { it.isNotEmpty() }
    val rest = query.split(' ').filter { token -> contexts.none { holds(it, token) != null } }.joinToString(" ")
    return if (rest.isNotEmpty() && rest != query) hintFor(rest) else null
}

internal class TermsMatch(
    override val quality: Double,
    override val groupQuality: Double,
    override val strong: Boolean,
    override val ranges: List<SearchRange>,
) : RankedMatch {
    override val score: Double get() = quality
    override val wholeWords: Boolean get() = quality >= WHOLE_WORD
}

private const val KEYWORD_QUALITY = 0.65

/** Below this, keyword prefixes match too much. A short query still matches a keyword it equals ("pr"). */
private const val KEYWORD_QUERY_MIN = 4

/** A name and its hidden keywords, for commands and projects. The fields fold once and can be kept. */
internal class TermFields(name: String, keywords: List<String>) {
    private val name = WeightedField(name, 1.0)
    private val long = listOf(this.name) + keywords.map { WeightedField(it, 0.6, FieldKind.Keyword) }

    // An alias typed in full ("pr") is deliberate, above a mere name prefix.
    private val short = listOf(this.name) + keywords.map { WeightedField(it, 0.8, FieldKind.WholeKeyword) }

    fun score(query: Query, typos: Boolean): TermsMatch? {
        val words = query.phrase ?: query.text
        // Filler words ("the ci") do not make a short query long.
        val meaningful = words.split(' ').filter { it !in FillerWords }.joinToString(" ").ifEmpty { words }
        val match = matchFields(query, if (meaningful.length < KEYWORD_QUERY_MIN) short else long, typos) ?: return null
        // A match only in hidden keywords must not put its group above a result whose name matches.
        val group = if (match.ranges.isNotEmpty()) match.quality else minOf(match.quality, KEYWORD_QUALITY)
        return TermsMatch(match.quality, group, match.strong, match.ranges)
    }
}
