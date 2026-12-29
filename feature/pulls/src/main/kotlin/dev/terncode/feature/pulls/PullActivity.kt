// What the activity of a pull request shows, ported from T3 Code at 2fe9f932 (MIT, see NOTICE):
// packages/client-runtime/src/pullRequestActivityFilter.ts (filterPullRequestActivity) and
// apps/mobile/src/features/pull-requests/PullRequestActivityFilters.tsx (the menus and their words).
package dev.terncode.feature.pulls

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Chip
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme

@Immutable
data class ActivityFilter(val kind: String = "all", val bots: Boolean = false, val resolved: Boolean = false, val newestFirst: Boolean = true) {
    companion object {
        private val VERDICTS = setOf("APPROVED", "CHANGES_REQUESTED")

        /** A bot's approval or change request is a verdict, not chatter. */
        private fun isVerdict(state: String) = state.trim().uppercase().replace('-', '_') in VERDICTS

        private fun count(a: Activity): Int {
            val inTalks = a.talks.flatMap { t -> t.comments.map { it.id } }.toSet()
            return a.comments.count { it.id !in inTalks } + a.talks.size + a.commits.size
        }

        /** What is shown, and how many were left out. */
        fun apply(a: Activity, f: ActivityFilter, provider: String = ""): Pair<Activity, Int> {
            val inTalks = a.talks.flatMap { t -> t.comments.map { it.id } }.toSet()
            val talks = if (f.kind == "commits") emptyList() else a.talks.filter { t ->
                (f.resolved || !t.resolved) && (f.bots || t.more > 0 || t.cursor != null || t.comments.any { !it.bot })
            }
            val comments = if (f.kind == "commits") emptyList() else a.comments.filter { c ->
                // GitLab keeps a withdrawal as an event of its own: hidden, the approval before it would seem to stand.
                c.id !in inTalks && (provider == "gitlab" && c.kind == "review" && c.verdict.equals("dismissed", ignoreCase = true) || (f.bots || !c.bot || isVerdict(c.verdict)) && (f.resolved || !c.verdict.trim().equals("dismissed", ignoreCase = true)))
            }
            val shown = a.copy(comments = comments, talks = talks, commits = if (f.kind == "comments") emptyList() else a.commits, isCut = f.kind != "commits" && a.isCut)
            return shown to count(a) - count(shown)
        }
    }
}

private val KINDS = listOf("all" to "All activity", "comments" to "Comments", "commits" to "Commits")

/** Which kind, what else to show, and which end first. */
@Composable
internal fun ActivityFilters(theme: Theme, f: ActivityFilter, hidden: Int, overlays: Overlays, change: (ActivityFilter) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
        Chip(theme, KINDS.first { it.first == f.kind }.second, icon = Icons.ChevronDown) {
            overlays.choose("Activity", KINDS.map { (id, title) -> Choice(id, title, selected = id == f.kind) }, find = false) { change(f.copy(kind = it)) }
        }
        Chip(theme, if (hidden > 0) "$hidden hidden" else "Show", icon = Icons.Eye) {
            val all = listOf(Choice("bots", "Bot comments", selected = f.bots), Choice("resolved", "Resolved or dismissed", selected = f.resolved))
            overlays.choose("Show in activity", all, find = false) { if (it == "bots") change(f.copy(bots = !f.bots)) else change(f.copy(resolved = !f.resolved)) }
        }
        Chip(theme, if (f.newestFirst) "Newest" else "Oldest", icon = if (f.newestFirst) Icons.ArrowDown else Icons.ArrowUp) { change(f.copy(newestFirst = !f.newestFirst)) }
    }
}
