// What may be done to a pull request, and how its merge stands, ported from T3 Code
// packages/client-runtime/src/pullRequestActions.ts (canPerformPullRequestAction) and
// apps/mobile/src/features/pull-requests/PullRequestMergeControls.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.runtime.Immutable
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.text
import dev.terncode.calls.words

/** Where it stands in the host's merge queue. */
@Immutable
data class MergeQueue(val state: String, val position: Int) {
    val words: String get() = "Queued (#$position, " + when (state) {
        "queued" -> "waiting"
        "mergeable" -> "ready to merge"
        "unmergeable" -> "cannot merge"
        "locked" -> "locked"
        else -> "awaiting checks"
    } + ")"
}

internal val Pull.queue: MergeQueue? get() = json["mergeQueue"]?.let { MergeQueue(it.words("state"), it.int("position")) }

internal val Pull.isOpen: Boolean get() = state == PullState.Open || state == PullState.Draft

/** The host does it, the viewer may, and it makes sense as the pull request stands. */
internal fun Pull.can(action: String): Boolean {
    if (!allows(action)) return false
    return when (action) {
        "reopen" -> state == PullState.Closed
        "revert" -> state == PullState.Merged
        "delete-branch" -> !isOpen && json.at("capabilities").flag("deleteBranch")
        // Of a current branch it does nothing, and a conflicting one cannot be updated cleanly.
        "update-branch" -> isOpen && behindBy > 0 && mergeability == "mergeable" && updateMethods.isNotEmpty()
        "approve-workflows" -> isOpen && workflowApprovals > 0
        "ready" -> state == PullState.Draft
        "draft" -> state == PullState.Open
        "merge" -> state == PullState.Open && mergeability != "conflicting" && mergeMethods.isNotEmpty()
        "enable-auto-merge" -> state == PullState.Open && autoMerge == false && mergeability != "conflicting" && mergeMethods.isNotEmpty()
        "disable-auto-merge" -> isOpen && autoMerge == true
        else -> isOpen
    }
}

/** Why the merge button says something else than "merge" (T3 `status.label`), or null when it merges. */
internal fun Pull.mergeStatus(): String? {
    queue?.let { return it.words }
    if (mergeability == "conflicting") return "Resolve conflicts to merge"
    if (autoMerge != true) return null
    return "Auto-merge pending" + json.text("autoMergeMethod")?.let { " ($it)" }.orEmpty()
}

internal val Pull.provider: String get() = json.words("provider")

/**
 * A row with the merge verdict a later read of the detail brought: hosts work it out late, so a list may not know of the
 * conflict yet (T3 `acceptsObservedMergeability`). The row itself when the detail says nothing newer about the same branches.
 */
internal fun PullRow.withVerdict(p: Pull): PullRow {
    val open = state == PullState.Open || state == PullState.Draft
    if (!open || !p.isOpen || p.mergeability.isEmpty() || p.mergeability == "unknown") return this
    if (p.head != head || p.base != base || instantOf(p.updatedAt) < instantOf(updatedAt)) return this
    val conflicting = p.mergeability == "conflicting"
    return if (conflicting == conflicts) this else copy(conflicts = conflicting)
}

/** Milliseconds; what is no time is the beginning. */
fun instantOf(iso: String): Long = runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrDefault(0L)

/** Reviews take no reactions on GitCafe and GitLab. */
internal fun Pull.canReactTo(c: Comment): Boolean = canReact && (c.kind != "review" || provider != "gitcafe" && provider != "gitlab")
