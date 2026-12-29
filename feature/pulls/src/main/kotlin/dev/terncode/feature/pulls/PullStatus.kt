// How a pull request's checks and reviews are summed up, ported from T3 Code
// apps/mobile/src/features/pull-requests/pullRequestStatus.ts (pullRequestChecksSummary, pullRequestReviewSummary,
// normalizedReviewState) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import java.time.Instant

enum class StatusTone { Good, Bad, Warning, Quiet }

/** [title] says how it stands; [count] is the short number beside it. */
data class StatusSummary(val title: String, val count: String?, val tone: StatusTone)

/** One reviewer's last word. [outdated]: an approval from before the newest commit. */
data class ReviewWord(val author: String, val state: String, val at: String, val outdated: Boolean)

data class ReviewSummary(val summary: StatusSummary, val reviews: List<ReviewWord>)

object PullStatus {
    private fun plural(n: Int, one: String, other: String) = "$n ${if (n == 1) one else other}"

    fun checks(checks: List<Check>): StatusSummary {
        val failed = checks.count { it.status == "failure" || it.status == "cancelled" }
        val required = checks.count { it.status == "action-required" }
        val pending = checks.count { it.status == "pending" }
        val passed = checks.count { it.status == "success" }
        val total = checks.size
        val count = if (total > 0) "$passed of $total" else null
        return when {
            failed > 0 -> plural(failed, "check failing", "checks failing").let { StatusSummary(it, count, StatusTone.Bad) }
            required > 0 -> StatusSummary("Checks need attention", "$required awaiting action", StatusTone.Warning)
            pending > 0 -> StatusSummary("Checks running", "$pending pending", StatusTone.Warning)
            passed > 0 -> StatusSummary(if (passed == total) "All checks passed" else "Checks completed", count, StatusTone.Good)
            else -> StatusSummary(if (total > 0) "Checks completed" else "No checks reported", count, StatusTone.Quiet)
        }
    }

    /** GitHub and Forgejo send uppercase review states; Bitbucket and GitCafe send lowercase. */
    fun state(reviewState: String): String = reviewState.uppercase().replace('-', '_')

    fun reviews(reviewers: List<String>, activity: Activity?): ReviewSummary {
        // Hosts write one login in either case.
        val latest = LinkedHashMap<String, Comment>()
        val comments = LinkedHashMap<String, Comment>()
        for (review in activity?.comments.orEmpty()) {
            val state = state(review.verdict)
            if (review.kind != "review" || state.isEmpty()) continue
            val key = review.author.lowercase().ifEmpty { review.id }
            val into = when (state) {
                "COMMENTED" -> comments
                "APPROVED", "CHANGES_REQUESTED", "DISMISSED" -> latest
                else -> continue
            }
            val before = into[key]
            if (before == null || time(review.at) >= time(before.at)) into[key] = review
        }
        val newestCommit = activity?.commits.orEmpty().maxOfOrNull { time(it.at) } ?: 0L
        val entries = LinkedHashMap<String, ReviewWord>()
        for ((key, r) in latest) {
            val state = state(r.verdict)
            // The host's own list of who approves outranks the dates; an approval it does not confirm is history.
            if (state == "DISMISSED" || r.confirmed == false) continue
            entries[key] = ReviewWord(r.author, state, r.at, r.confirmed == null && state == "APPROVED" && time(r.at) < newestCommit)
        }
        for (login in activity?.approvers.orEmpty()) entries[login.lowercase()] = ReviewWord(login, "APPROVED", "", false)
        for ((key, r) in comments) if (key !in latest && key !in entries) entries[key] = ReviewWord(r.author, "COMMENTED", r.at, false)
        val reviews = entries.values.toList()
        val requested = reviews.count { it.state == "CHANGES_REQUESTED" }
        val approved = reviews.filter { it.state == "APPROVED" && !it.outdated }
        val commented = reviews.count { it.state == "COMMENTED" }
        val summary = when {
            requested > 0 -> StatusSummary("Changes requested", plural(requested, "reviewer", "reviewers"), StatusTone.Bad)
            approved.isNotEmpty() -> StatusSummary(if (approved.size == 1 && approved[0].author.isNotEmpty()) "Approved by ${approved[0].author}" else "Reviews approved", "${approved.size} approved", StatusTone.Good)
            commented > 0 && reviewers.isEmpty() -> StatusSummary("Reviews", "$commented commented", StatusTone.Quiet)
            reviewers.isNotEmpty() -> StatusSummary("Awaiting review", "${reviewers.size} requested", StatusTone.Quiet)
            else -> StatusSummary("Request a review", "None assigned", StatusTone.Quiet)
        }
        return ReviewSummary(summary, reviews)
    }

    private fun time(iso: String): Long = runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
}
