// The words and what is held are of T3 Code apps/mobile/src/features/threads/worktree-setup-card.tsx
// (WorktreeSetupFoldChip, WorktreeSetupSummaryRow) and use-worktree-setup.ts at bd8b92385 (MIT, see NOTICE). Tern says
// them in a line at the end of the thread.
package dev.terncode.live

import dev.terncode.calls.asText
import dev.terncode.calls.at
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.cards.SetupPhase
import dev.terncode.feature.cards.SetupStage
import dev.terncode.feature.cards.SetupView
import dev.terncode.feature.cards.StageState
import dev.terncode.feature.thread.model.LineMark
import dev.terncode.feature.thread.model.LineOrder
import dev.terncode.feature.thread.model.StatusLine
import java.time.Instant
import kotlinx.serialization.json.JsonElement

/** A worktree's setup, and the line that is left of it once the agent has begun. */
internal object SetupLines {
    /** Null: it is over and there is nothing to look at. */
    fun after(view: SetupView): StatusLine? = when {
        view.phase == SetupPhase.Running -> line("Background setup is still running" + if (view.script.isEmpty()) "" else ": ${view.script}")
        view.phase == SetupPhase.Failed -> line("Worktree setup failed")
        view.phase == SetupPhase.Cancelled -> line("Worktree setup cancelled")
        view.failed -> line("Worktree ready, setup script failed")
        else -> null
    }

    private fun line(words: String) = StatusLine(StatusLine.SETUP, LineMark.Terminal, words, words, "", "", LineOrder.Dismiss)

    /** Of a `WorktreeSetupSnapshot`. */
    fun view(s: JsonElement): SetupView {
        val script = s.at("setupScript").words("name")
        return SetupView(
            when (s.text("phase")) {
                "running" -> SetupPhase.Running
                "failed" -> SetupPhase.Failed
                "cancelled" -> SetupPhase.Cancelled
                else -> SetupPhase.Done
            },
            // The agent's start is the thread's own, not the worktree's.
            s.list("stages").filter { it.text("id") != "agent" }.map { stage(it, script) },
            time(s.text("startedAt")), time(s.text("endedAt")), s.words("error"), script,
        )
    }

    private fun stage(s: JsonElement, script: String): SetupStage {
        val id = s.text("id")
        val status = s.text("status")
        return SetupStage(
            when (id) {
                "check-project" -> "Check project and base branch"
                "fetch" -> "Fetch base branch"
                "checkout" -> "Check out files"
                "submodules" -> "Init submodules"
                "setup-script" -> script.ifEmpty { "Run setup script" }
                else -> id.orEmpty().replace('-', ' ').replaceFirstChar { it.uppercaseChar() }
            },
            when (status) {
                "running" -> StageState.Running
                "done" -> StageState.Done
                "skipped" -> StageState.Skipped
                "warning" -> StageState.Warned
                "failed" -> StageState.Failed
                else -> StageState.Waiting
            },
            when {
                status == "pending" -> ""
                status == "skipped" -> s.text("detail") ?: "Skipped"
                id == "checkout" && status == "running" && s.long("percent") != null -> "${s.long("percent")}%"
                else -> s.words("detail")
            },
            time(s.text("startedAt")), time(s.text("endedAt")), s.list("tail").mapNotNull { it.asText }.takeLast(TAIL), id == "setup-script",
        )
    }

    private fun time(iso: String?): Long = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0

    private const val TAIL = 4
}
