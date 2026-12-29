// Ported from T3 Code apps/mobile/src/features/pull-requests/PullRequestOverviewLoading.tsx (the summary shown while the
// detail is read) and PullRequestRouteScreen.tsx ("repo · Offline") at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** What the page shows before the pull request is read: the copy kept on the device, else the host's short summary. Main thread. */
@Stable
class PullFirst(private val calls: MachineCalls, private val key: PullKey, private val copies: PullCopies?) {
    /** The host's summary, while nothing better is there. */
    var summary by mutableStateOf<JsonObject?>(null)
        private set

    /** What is shown is the copy kept on the device, not read anew yet. */
    var isCopy by mutableStateOf(false)
        private set

    /** The copy, if [show] still wants one when it is read, and the summary. [show] is false when the detail came first. */
    fun start(scope: CoroutineScope, show: (Pull) -> Boolean) {
        scope.launch {
            val json = withContext(Dispatchers.IO) { copies?.read(key) } ?: return@launch
            if (show(withContext(Dispatchers.Default) { Pull(key, json) })) isCopy = true
        }
        if (summary == null) scope.launch {
            summary = calls.ask("pullRequests.summary", key.payload()).value as? JsonObject
        }
    }

    /** The detail came: it is what is shown, and the copy from now on. */
    fun read(scope: CoroutineScope, detail: JsonObject) {
        isCopy = false
        summary = null
        val copies = copies ?: return
        scope.launch(Dispatchers.IO) { copies.write(key, detail) }
    }
}

/** T3's skeleton: how it stands, the title, then checks, reviews and the branch as the summary says them. */
@Composable
internal fun PullSummary(theme: Theme, s: JsonObject) {
    val state = stateOf(s)
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (state == PullState.Merged) Icons.Merged else Icons.PullRequest, stateInk(theme, state), size = 16.dp)
            Text(state.words, Type.labelM, stateInk(theme, state))
        }
        Text(s.words("title"), Type.titleL, theme.text.primary, Modifier.semantics { heading() })
        s.at("author").text("login")?.let { Text(it, Type.labelM, theme.text.secondary) }
        val (checks, checksIcon, checksInk) = when (s.text("checksState")) {
            "passing" -> Triple("Checks completed", Icons.Check, theme.status.success)
            "failing" -> Triple("Checks failing", Icons.Warning, theme.status.dangerText)
            "pending" -> Triple("Checks running", Icons.Clock, theme.text.tertiary)
            else -> Triple("Checks", Icons.Clock, theme.text.tertiary)
        }
        SummaryLine(theme, checks, checksIcon, checksInk)
        val (review, reviewInk) = when (s.text("reviewDecision")) {
            "changes-requested" -> "Changes requested" to theme.status.dangerText
            "approved" -> "Reviews approved" to theme.status.success
            "review-required" -> "Review required" to theme.text.tertiary
            else -> "Reviews" to theme.text.tertiary
        }
        SummaryLine(theme, review, Icons.Check, reviewInk)
        val base = s.words("baseBranch")
        when (s.text("mergeability")) {
            "conflicting" -> SummaryLine(theme, "Conflicts with $base", Icons.Warning, theme.status.dangerText)
            "mergeable" -> SummaryLine(theme, "No conflicts with $base", Icons.Check, theme.status.success)
            else -> SummaryLine(theme, "Branch", Icons.Branch, theme.text.tertiary)
        }
    }
}

@Composable
private fun SummaryLine(theme: Theme, words: String, icon: IconShape, ink: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, ink, size = 16.dp)
        Text(words, Type.labelL, theme.text.primary)
    }
}
