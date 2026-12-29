// Ported from T3 Code packages/client-runtime/src/state/threadExecution.ts (providerStartingPhase, presentProviderStarting,
// startupPhaseFor, runHasProviderOutput, the provider part of summarizeThreadRun) and packages/contracts/src/model.ts
// (PROVIDER_DISPLAY_NAMES) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.sync

import dev.terncode.protocol.model.ProviderSession
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.thread.ThreadData

/** What a provider that has not answered yet is doing, in the words of T3's run strip. */
object Starting {
    /** `PROVIDER_DISPLAY_NAMES`, by driver. */
    internal val NAMES = mapOf(
        "antigravity" to "Antigravity", "codex" to "Codex", "claudeAgent" to "Claude", "cursor" to "Grok Build",
        "grok" to "Grok Build (legacy ACP)", "fx" to "fx", "kiro" to "Kiro", "muse" to "Muse Code", "acpRegistry" to "ACP Registry",
        "pi" to "Pi", "opencode" to "OpenCode",
    )
    private val LIVE_SESSION = setOf("ready", "running", "waiting")

    /** Phases a provider can report while it prepares a turn; an unknown one keeps the plain label. */
    fun phaseWords(phase: String?, driver: String?): String {
        val provider = driver?.let(NAMES::get) ?: return "Starting"
        return when (phase) {
            "plugins" -> "Loading $provider plugins"
            "mcp" -> "Starting $provider MCP servers"
            "hooks" -> "Loading $provider hooks"
            "skills" -> "Loading $provider rules and skills"
            "resume" -> "Resuming $provider session"
            "connecting" -> "Connecting to $provider"
            else -> "Starting $provider"
        }
    }

    /** The words for [run] while its provider starts, or null once it answers (or where nothing is starting). */
    fun of(data: ThreadData, run: Run): String? {
        val records = data.records
        val turn = if (run.status in ACTIVITY) run.activeAttemptId?.let { a -> records.providerTurns.filter { it.runAttemptId == a }.maxByOrNull { it.ordinal } } else null
        val session = records.providerSessions.lastOrNull { it.providerInstanceId == run.providerInstanceId }
        val phase = phaseOf(data, session)
        val starts = when (turn?.status) {
            null -> run.status in STARTING && (phase != null || session == null || session.status !in LIVE_SESSION)
            "pending", "running" -> phase != null && !hasOutput(data, run.id)
            else -> false
        }
        return if (starts) phaseWords(phase, session?.driver) else null
    }

    /** A session shared by several threads names the one thread its phase describes. */
    private fun phaseOf(data: ThreadData, session: ProviderSession?): String? =
        session?.takeIf { it.startupPhaseThreadId == null || it.startupPhaseThreadId == data.thread.id }?.startupPhase

    /** A phase only describes a run that has not answered yet. */
    private fun hasOutput(data: ThreadData, runId: String): Boolean = data.items.any { it.runId == runId && it.providerTurnId != null && it !is UserMessageItem }

    private val ACTIVITY = setOf(RunStatus.Preparing, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)
    private val STARTING = setOf(RunStatus.Starting, RunStatus.Running)
}
