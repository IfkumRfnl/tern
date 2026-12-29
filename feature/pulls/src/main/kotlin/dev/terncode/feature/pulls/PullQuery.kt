// Ported from T3 Code packages/client-runtime/src/pullRequestQuery.ts (parsePullRequestQuery, combinePullRequestFilters,
// boundPullRequestFilters) at origin/main bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

/** What a search typed into the list says: words to look for, and the qualifiers the list can apply. */
data class PullQuery(
    val text: String,
    val labels: List<List<String>> = emptyList(),
    val excludedLabels: List<String> = emptyList(),
    val author: String? = null,
    val draft: String? = null,
    val review: String? = null,
    val checks: String? = null,
    /** Two authors were typed: neither goes, and the menu's does not come back in their place. */
    val authorsDiffer: Boolean = false,
) {
    companion object {
        private val ReviewValues = mapOf(
            "approved" to "approved", "changes_requested" to "changes-requested", "changes-requested" to "changes-requested",
            "required" to "review-required", "review-required" to "review-required", "none" to "none",
        )
        private val ChecksValues = mapOf("success" to "passing", "passing" to "passing", "failure" to "failing", "failing" to "failing")

        // GitHub's own qualifiers the list cannot apply: dropped, so a pasted GitHub query keeps its results.
        private val Ignored = (
            "archived assignee base closed commenter comments created head in interactions involves language linked mentions merged " +
                "milestone no org project reactions repo review-involves review-requested reviewed-by sort state team team-review-requested " +
                "team-review-requested-user updated user user-review-requested"
            ).split(' ').toSet()

        // `\"` escapes a quote unless a space, comma or the end follows: then it closes after a literal `\`.
        private const val QUOTED = """"((?:[^"\\]|\\"(?![\s,]|$)|\\)*)""""
        private val Token = Regex("""(?:[^\s"]|$QUOTED)+""")
        private val Phrase = Regex("^$QUOTED$")
        private val DrivePath = Regex("""^[A-Za-z]:\\""")
        private val Handle = Regex("""^@(?!me$)(?=[^\s@])""", RegexOption.IGNORE_CASE)
        private val QuotedOrStray = Regex("""$QUOTED|"""")
        private val ListItem = Regex("""(?:[^,"]|$QUOTED)+""")
        private val Qualifier = Regex("""^(-?)([A-Za-z][A-Za-z0-9_-]*):(.*)$""")
        private const val MOST_VALUES = 10
        private const val MOST_LENGTH = 200

        private fun bounded(value: String, limit: Int): String {
            val cut = if (value.length > limit && value[limit - 1].isHighSurrogate()) limit - 1 else limit
            return value.take(cut).trim()
        }

        private fun valueOf(raw: String): String = QuotedOrStray.replace(raw) { m -> m.groups[1]?.value?.replace("\\\"", "\"").orEmpty() }.trim()

        private fun listOf(raw: String): List<String> = ListItem.findAll(raw).map { valueOf(it.value) }.filter { it.isNotEmpty() }.toList()

        private fun authorKey(login: String) = login.lowercase().let { if (it == "@me") "me" else it }

        private fun names(all: List<String>): List<String> =
            all.map { bounded(it, MOST_LENGTH) }.filter { it.isNotEmpty() }.distinctBy { it.trim().lowercase() }.take(MOST_VALUES)

        fun parse(raw: String): PullQuery {
            val text = ArrayList<String>()
            val labels = ArrayList<List<String>>()
            val excluded = ArrayList<String>()
            var author: String? = null
            var authors = 0
            var draft: String? = null
            var review: String? = null
            var checks: String? = null
            for (m in Token.findAll(raw)) {
                val token = m.value
                val q = Qualifier.find(token)
                val value = if (q == null) "" else valueOf(q.groupValues[3])
                val negated = q?.groupValues?.get(1) == "-"
                val key = if (value.isEmpty()) "" else q?.groupValues?.get(2)?.lowercase().orEmpty()
                when (key) {
                    "label" -> {
                        val n = names(listOf(q!!.groupValues[3]))
                        if (n.isNotEmpty()) {
                            if (negated) excluded += n else labels += n
                            continue
                        }
                    }
                    "author" -> {
                        if (negated) continue
                        val login = bounded(Handle.replaceFirst(value, ""), MOST_LENGTH)
                        // Two different logins: GitHub ORs them, the request carries one, so none.
                        if (authors == 0) author = login else if (author == null || authorKey(author) != authorKey(login)) author = null
                        authors++
                        continue
                    }
                    "draft" -> if (value.lowercase() == "true" || value.lowercase() == "false") {
                        draft = if ((value.lowercase() == "true") != negated) "only" else "hide"
                        continue
                    }
                    "review" -> {
                        val v = ReviewValues[value.lowercase()]
                        if (v != null) {
                            // The list has no "not" for one value: a negated one is dropped, not searched.
                            if (!negated) review = v
                            continue
                        }
                    }
                    "status", "checks" -> {
                        if (key == "status" && value.lowercase() == "pending") continue
                        val v = ChecksValues[value.lowercase()]
                        if (v != null) {
                            if (!negated) checks = v
                            continue
                        }
                    }
                    "is" -> {
                        if (value.lowercase() == "draft") draft = if (negated) "hide" else "only"
                        continue
                    }
                    "" -> Unit
                    else -> {
                        if (key in Ignored) continue
                        if (!negated && key == "type" && value.lowercase() == "pr") continue
                        if (!value.startsWith("/") && !DrivePath.containsMatchIn(token)) {
                            val space = q!!.groupValues[2] + ":"
                            val n = names(
                                listOf(space + q.groupValues[3]).mapIndexed { i, name -> if (i == 0 || ':' in name) name else space + name }
                                    .filterIndexed { i, name -> i > 0 || name != space },
                            )
                            if (n.isNotEmpty()) {
                                if (negated) excluded += n else labels += n
                                continue
                            }
                        }
                    }
                }
                // Hosts look for the words or quote them whole, so a phrase's own quotes would be looked for too.
                (if (Phrase.matches(token)) valueOf(token) else token).takeIf { it.isNotEmpty() }?.let { text += it }
            }
            return PullQuery(
                bounded(text.joinToString(" "), MOST_LENGTH),
                labels.distinctBy { g -> g.map { it.trim().lowercase() }.toSortedSet().toString() }.take(MOST_VALUES),
                excluded.distinctBy { it.trim().lowercase() }.take(MOST_VALUES),
                author, draft, review, checks, authorsDiffer = authors > 1 && author == null,
            )
        }
    }
}
