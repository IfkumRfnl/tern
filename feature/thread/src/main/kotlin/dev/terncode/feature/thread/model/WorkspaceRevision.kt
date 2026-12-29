// Ported from T3 Code packages/client-runtime/src/state/threadDetail.ts (deriveWorkspaceMutationId) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.CheckpointItem
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FileChangeItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.TimelineRow

/**
 * What changes when the agent may have changed the workspace, so its pictures are fetched again. Commands, tools and helpers
 * count as file changes do: they may write without saying where. A tool still at work before the last settled one counts, so
 * one that ends late in the background changes it too. Null: nothing has touched the workspace.
 */
internal object WorkspaceRevision {
    fun of(rows: List<TimelineRow>): String? {
        var last: String? = null
        var checkpoint: String? = null
        var unsettled = 0
        for (i in rows.indices.reversed()) {
            val item = rows[i].item
            if (checkpoint == null && item is CheckpointItem && item.status == ItemStatus.Completed) checkpoint = item.id
            if (item !is CommandExecutionItem && item !is FileChangeItem && item !is DynamicToolItem && item !is SubagentItem) continue
            if (item.status == ItemStatus.Pending || item.status == ItemStatus.Running || item.status == ItemStatus.Waiting) {
                if (last != null) unsettled++
                continue
            }
            if (last == null) last = item.id
        }
        if (last == null && checkpoint == null) return null
        return if (unsettled == 0) "$last|$checkpoint" else "$last|$checkpoint|$unsettled"
    }
}
