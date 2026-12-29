// Follows T3 Code packages/contracts/src/orchestrationV2.ts (isProviderNativeSubagentThread) and
// packages/client-runtime/src/state/threadExecution.ts (deriveProviderSubagentStatus) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.model.SubagentBar
import dev.terncode.sync.ServerClock
import dev.terncode.sync.thread.ThreadData
import java.time.Instant

/** A thread that a provider started as its own subagent takes no messages: its bar, or null for any other thread. */
internal fun subagentBarOf(data: ThreadData, environmentId: String): SubagentBar? {
    val thread = data.thread
    if (thread.lineage?.relationshipToParent != "subagent" || thread.creationSource != "provider") return null
    val node = data.records.nodes.lastOrNull { it.kind == "root_turn" && it.runId == null }
    // Counted live on the phone's clock (T3 toServerClock).
    fun phone(iso: String?) = iso?.let(::millisOf)?.let { ServerClock.toPhone(environmentId, it) }
    return SubagentBar(node?.status, phone(node?.startedAt), phone(node?.completedAt), thread.lineage?.parentThreadId)
}

private fun millisOf(iso: String): Long? = runCatching { Instant.parse(iso).toEpochMilli() }.getOrNull()
