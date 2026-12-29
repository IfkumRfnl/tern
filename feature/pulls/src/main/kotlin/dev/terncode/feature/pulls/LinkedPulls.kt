// The thread's linked pull requests as the branch menu and the Git overview list them, ported from T3 Code
// packages/client-runtime/src/threadPullRequests.ts (openFirstPullRequestListLines, selectInlineLinkedPullRequests,
// linkedPullRequestMenuTitle, truncateEnd) and apps/mobile/src/features/threads/ThreadGitControls.logic.ts
// (linkedPullRequestMenuSubtitle) at 4d7a7c2ad (MIT, see NOTICE).
package dev.terncode.feature.pulls

import java.text.BreakIterator

/** One link as the thread has it. [state] is null until the host has read the pull request. */
data class LinkedPullFacts(val url: String, val number: Int, val state: String?, val isDraft: Boolean, val title: String)

/** What a row says. [open]: not merged or closed, or not known yet. */
data class LinkedPullLine(val url: String, val title: String, val subtitle: String, val state: String?, val isDraft: Boolean) {
    val open: Boolean get() = state == null || state == "open"
}

object LinkedPulls {
    /** How many the branch menu shows; one more row leads to the rest. */
    const val INLINE = 3
    private const val SUBTITLE = 44

    /** The open ones first, then the rest, each in the order they came. */
    fun lines(links: List<LinkedPullFacts>): List<LinkedPullLine> {
        val all = links.map { LinkedPullLine(it.url, title(it.url, it.number), subtitle(it), it.state, it.isDraft) }
        return all.filter { it.open } + all.filterNot { it.open }
    }

    /** `PR #12`, or `MR #3` on GitLab. */
    fun title(url: String, number: Int): String = "${if ("/merge_requests/" in url) "MR" else "PR"} #$number"

    /** `Open · Its title`, cut to fit, or that the host has not read it yet. */
    fun subtitle(link: LinkedPullFacts): String {
        val state = link.state ?: return "Waiting for host state"
        val label = when {
            state == "open" && link.isDraft -> "Draft"
            state == "merged" -> "Merged"
            state == "closed" -> "Closed"
            else -> "Open"
        }
        return truncateEnd("$label · ${link.title}", SUBTITLE)
    }

    /** "{open} open · {linked} linked", under the row that leads to all of them. */
    fun overflow(lines: List<LinkedPullLine>): String = "${lines.count { it.open }} open · ${lines.size} linked"

    /** At most [max] characters with the `…`, cut between whole characters as people see them. */
    fun truncateEnd(value: String, max: Int): String {
        if (value.length <= max) return value
        if (max <= 0) return ""
        val limit = max - 1
        val graphemes = BreakIterator.getCharacterInstance().also { it.setText(value) }
        val end = if (graphemes.isBoundary(limit)) limit else graphemes.preceding(limit).coerceAtLeast(0)
        return value.substring(0, end).trimEnd() + "…"
    }
}
