// Which place a queued message moves to is ported from T3 Code apps/mobile/src/features/threads/ThreadQueueControl.tsx and
// packages/client-runtime/src/state/threadWorkflows.ts (getUserQueuedThreadRuns) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus

/** Moving a message among those that wait for the run to end. */
internal object QueueMoves {
    /** [beforeRunId] null: to the end. */
    data class Move(val runId: String, val beforeRunId: String?)

    /** Null where there is nowhere to go, or the message waits no more. What the machine queued by itself is not in the list the user sees. */
    fun target(runs: List<Run>, messages: List<Message>, messageId: String, up: Boolean): Move? {
        val own = messages.filter { it.delegatedCompletion != null || it.notification != null }.mapTo(HashSet()) { it.id }
        val queued = runs.filter { it.status == RunStatus.Queued && it.userMessageId != null && it.userMessageId !in own }
            .sortedWith(compareBy<Run>({ it.queuePosition?.toLong() ?: it.ordinal }, { it.ordinal }))
        val at = queued.indexOfFirst { it.userMessageId == messageId }
        if (at < 0) return null
        if (up) return if (at == 0) null else Move(queued[at].id, queued[at - 1].id)
        return if (at == queued.lastIndex) null else Move(queued[at].id, queued.getOrNull(at + 2)?.id)
    }
}
