// When a running thread can take a steer follows T3 Code packages/client-runtime/src/state/threadWorkflows.ts
// (resolveThreadProviderSession, runStopRequested, threadCanSteer, deriveThreadQueueWorkflowState) and
// apps/mobile/src/state/use-thread-composer-state.ts (canSteerActiveTurn) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.feature.composer.model.SteerMessage
import dev.terncode.feature.composer.model.compactionBlocksSteering
import dev.terncode.feature.composer.model.isCompactionCommand
import dev.terncode.protocol.model.CompactionItem
import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.ProviderSession
import dev.terncode.protocol.model.Role
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.thread.ThreadData
import kotlinx.serialization.json.JsonElement

/** Where a running thread can take a steer. Keeps the parsed capabilities of the last list of sessions it was given. */
internal class Steering {
    private var turnsOf: Any? = null
    private var turnsAre: JsonElement? = null

    /** The `turns` capabilities of the session the thread runs on, null when none is attached yet. */
    @Synchronized
    fun turns(data: ThreadData): JsonElement? {
        if (turnsOf !== data.records.providerSessions || turnsOf == null) {
            turnsOf = data.records.providerSessions
            turnsAre = sessionOf(data)?.capabilities?.let { runCatching { it.parse() }.getOrNull() }.at("turns")
        }
        return turnsAre
    }

    /** A queued message can be moved into the active run (T3's canPromoteToSteer). */
    fun canPromote(data: ThreadData): Boolean {
        val run = activeRun(data.records.runs) ?: return false
        if (isCompactionRun(data, run)) return true
        val turns = turns(data)
        val steers = steers(turns)
        return when (run.status) {
            RunStatus.Preparing, RunStatus.Starting -> turns == null || steers
            RunStatus.Running -> steers && run.activeAttemptId != null && data.records.providerTurns.any { it.runAttemptId == run.activeAttemptId && it.status == "running" }
            else -> false
        }
    }

    /** The active run only compacts: a queued message may go into it, even one that needs its own turn (T3's promoteSkipsCompaction). */
    fun promoteSkipsCompaction(data: ThreadData): Boolean = activeRun(data.records.runs)?.let { isCompactionRun(data, it) } == true

    /** A queued message may go now: into the active run, or as the next one. Stop blocks it, unless the run is only a compaction. */
    fun canSendQueued(data: ThreadData): Boolean {
        val run = activeRun(data.records.runs) ?: return true
        return canPromote(data) && (isCompactionRun(data, run) || !stopRequested(data, run.id))
    }

    /** What the composer's send does with a run on: steer only where this holds, else it queues (T3's canSteerActiveTurn). */
    fun canSteer(data: ThreadData): Boolean {
        val run = activeRun(data.records.runs) ?: return true
        if (!canPromote(data) || stopRequested(data, run.id)) return false
        val (command, compacting) = compaction(data, run.id)
        val messages = data.records.messages.filter { it.id == run.userMessageId }.map { SteerMessage(it.id, it.text, it.attachments.size) }
        return !compactionBlocksSteering(command, compacting, turns(data).flag("activeSteeringDuringCompaction"), run.userMessageId, hasRun = true, messages = messages)
    }

    companion object {
        private fun steers(turns: JsonElement?) = turns.flag("supportsActiveSteering") || turns.flag("supportsInterrupt") && turns.flag("supportsSteeringByInterruptRestart")

        /** The server rejects a steer into a run that Stop has reached, though the run still reads as running. */
        fun stopRequested(data: ThreadData, runId: String?): Boolean =
            runId != null && data.items.any { it is InterruptRequestItem && it.runId == runId && it.status != ItemStatus.Cancelled }

        /** The session of the active run's provider thread, else of the thread's, else the last one that still stands. */
        fun sessionOf(data: ThreadData): ProviderSession? {
            val records = data.records
            val threadId = activeRun(records.runs)?.providerThreadId ?: data.thread.activeProviderThreadId
            val attached = threadId?.let { id -> records.providerThreads.firstOrNull { it.id == id } }
                ?: records.providerThreads.firstOrNull { it.appThreadId == data.thread.id && it.providerSessionId != null }
            val sessionId = attached?.providerSessionId
            if (sessionId != null) return records.providerSessions.firstOrNull { it.id == sessionId }
            return records.providerSessions.lastOrNull { it.status != "stopped" && it.status != "error" }
        }

        private fun isCompactionRun(data: ThreadData, run: Run): Boolean =
            data.records.messages.any { it.id == run.userMessageId && it.role == Role.User && isCompactionCommand(it.text, it.attachments.size) }

        /** An explicit `/compact` of the run that has not ended, and a compaction that is running in it. */
        private fun compaction(data: ThreadData, runId: String): Pair<Boolean, Boolean> {
            var command = false
            var ended = false
            var running = false
            for (i in data.items.indices.reversed()) {
                val item = data.items[i]
                if (item.runId != runId) continue
                when {
                    item is CompactionItem && item.status == ItemStatus.Running -> running = true
                    item is CompactionItem && item.status in ENDED -> ended = true
                    item is UserMessageItem && isCompactionCommand(item.text, item.attachments.size) -> command = true
                }
            }
            return Pair(command && !ended, running)
        }

        private val ENDED = setOf(ItemStatus.Completed, ItemStatus.Failed, ItemStatus.Interrupted, ItemStatus.Cancelled)
    }
}
