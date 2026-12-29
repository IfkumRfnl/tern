package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.items
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.pulls.LinkedPullFacts
import dev.terncode.feature.pulls.LinkedPulls
import dev.terncode.feature.pulls.PullKey
import dev.terncode.feature.thread.model.WatchedPull
import dev.terncode.feature.thread.view.LinkedPull
import dev.terncode.feature.thread.view.PullMark
import dev.terncode.feature.thread.view.PullPhase
import dev.terncode.protocol.model.RawJson

/** A pull request that belongs to a thread. */
/** [source]: how it came to be the thread's. [watched]: the agent is told of what becomes of it. [facts]: what its row says. */
internal class PullLink(val key: PullKey, val mark: PullMark, val url: String, val source: String, val watched: Boolean, val facts: LinkedPullFacts)

/** The rows of the branch menu, open ones first. */
internal fun linkedPulls(links: List<PullLink>): List<LinkedPull> {
    val phases = links.associate { it.url to it.mark.phase.takeIf { _ -> it.facts.state != null } }
    return LinkedPulls.lines(links.map { it.facts }).map { LinkedPull(it.url, it.title, it.subtitle, phases[it.url]) }
}

/** Of a thread's own words about its pull requests, the latest first. */
internal fun pullLinks(environmentId: String, projectId: String, links: RawJson?): List<PullLink> {
    val all = links?.let { runCatching { it.parse() }.getOrNull() } ?: return emptyList()
    return all.items.filter { it.int("number") > 0 }.sortedByDescending { it.words("linkedAt") }.map { l ->
        val s = l.at("snapshot")
        val phase = when {
            s.text("state") == "merged" -> PullPhase.Merged
            s.text("state") == "closed" -> PullPhase.Closed
            s.flag("isDraft") -> PullPhase.Draft
            else -> PullPhase.Open
        }
        val facts = LinkedPullFacts(l.words("url"), l.int("number"), s.text("state"), s.flag("isDraft"), s.words("title"))
        PullLink(PullKey(environmentId, projectId, l.words("host"), l.words("repository"), l.int("number")), PullMark(l.int("number"), phase), l.words("url"), l.words("source"), l.at("watch") != null, facts)
    }
}

/**
 * The pull requests of the thread as its background-work sheet shows those it watches: T3's `WatchRow`
 * (ThreadBackgroundWorkSheet.tsx at bd8b92385, MIT, see NOTICE).
 */
internal fun watchedPulls(links: RawJson?): List<WatchedPull> {
    val all = links?.let { runCatching { it.parse() }.getOrNull() } ?: return emptyList()
    return all.items.filter { it.at("watch") != null }.map { l ->
        val number = l.int("number")
        val repository = l.words("repository")
        val id = WatchedPull.taskId(l.words("host"), repository, number)
        val s = l.at("snapshot") ?: return@map WatchedPull(id, "$repository #$number", repository, l.words("url"))
        val open = s.text("state") == "open"
        val draft = s.flag("isDraft")
        val conflicting = s.text("mergeability") == "conflicting"
        val conflict = open && !draft && conflicting
        val review = s.text("reviewDecision")
        val checks = s.text("checksState")
        WatchedPull(
            id, s.words("title").ifEmpty { "$repository #$number" }, repository, l.words("url"),
            when {
                s.text("state") == "merged" -> PullPhase.Merged
                !open -> PullPhase.Closed
                draft -> PullPhase.Draft
                else -> PullPhase.Open
            },
            s.int("additions"), s.int("deletions"),
            when {
                conflict -> s.text("baseBranch")?.let { "Conflicts with $it" } ?: "Has conflicts"
                !open -> null
                review == "changes-requested" -> "Changes requested"
                review == "approved" -> "Approved"
                review == "review-required" -> "Review"
                else -> null
            },
            conflict, checks.takeIf { open }, WatchedPull.priorityOf(open, conflicting, review, checks, draft),
        )
    }
}

/** Of an address such as `https://github.com/owner/repo/pull/7`; null for one that is no pull request. */
internal fun pullKeyOf(url: String, environmentId: String, projectId: String): PullKey? {
    val m = Regex("^https?://([^/]+)/(.+?)/(?:-/)?(?:pull|pulls|merge_requests|pull-requests|pullrequest)/([0-9]+)(?:[/?#].*)?$").find(url) ?: return null
    return PullKey(environmentId, projectId, m.groupValues[1].lowercase(), m.groupValues[2], m.groupValues[3].toIntOrNull() ?: return null)
}
