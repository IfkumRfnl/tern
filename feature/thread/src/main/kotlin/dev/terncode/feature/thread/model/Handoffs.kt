// Ported from T3 Code packages/client-runtime/src/handoff.ts (`resolveHandoffEndpoints`, `latestRunModelBefore`,
// `resolvePendingHandoff`) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.HandoffItem
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus

object Handoffs {
    /** An account's kind of agent, and [group]: accounts of one group go on with each other's sessions. */
    class Provider(val driver: String, val group: String?)

    /** The sides of a handoff; a model it does not name is that of the last run there before it. */
    internal fun of(item: HandoffItem, runs: List<Run>): Handoff {
        val run = item.runId?.let { id -> runs.firstOrNull { it.id == id } }
        val instance = item.toProviderInstanceId.orEmpty()
        val to = item.toModel?.ifEmpty { null } ?: run?.takeIf { it.providerInstanceId == instance }?.modelSelection?.model
        val from = item.fromModelSelections.map { HandoffEnd(it.instanceId, it.model) }.ifEmpty {
            item.fromProviderInstanceIds.map { id ->
                HandoffEnd(id, runs.filter { it.providerInstanceId == id && (run == null || it.ordinal < run.ordinal) }.maxByOrNull { it.ordinal }?.modelSelection?.model.orEmpty())
            }
        }
        return Handoff(from.distinct(), HandoffEnd(instance, to.orEmpty()))
    }

    /**
     * What the next message would hand the thread's context to, chosen [next] in the composer; null when nothing is handed
     * over. [fresh]: it starts a session that knows nothing of before. [isAside]: the run is a scheduled task's, a conversation of its own.
     */
    fun pending(runs: List<Run>, next: HandoffEnd?, fresh: Boolean, isAside: (Run) -> Boolean, provider: (String) -> Provider?): Handoff? {
        if (fresh || next == null || next.instance.isEmpty()) return null
        val latest = runs.lastOrNull { it.status != RunStatus.RolledBack } ?: return null
        if (latest.freshContext && latest.startedAt == null && latest.status in BEGINNING && !isAside(latest)) return null
        // A handoff is written before the agent starts: its row is there already.
        val from = runs.lastOrNull { it.status != RunStatus.RolledBack && (it.startedAt != null || it.status == RunStatus.Starting && it.contextHandoffId != null) }?.modelSelection ?: return null
        if (from.instanceId == next.instance) return null
        val source = provider(from.instanceId)
        val target = provider(next.instance)
        // The group is no part of what is kept on the phone (it can name a folder of the machine): until the machine has told it,
        // two accounts of one kind of agent say nothing.
        if (source != null && source.driver == target?.driver && (source.group == null || target.group == null || source.group == target.group)) return null
        return Handoff(listOf(HandoffEnd(from.instanceId, from.model)), next)
    }

    private val BEGINNING = setOf(RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting)
}
