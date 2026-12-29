// After T3 Code packages/contracts/src/orchestrationV2.ts (`thread.group.set`) and client-runtime state/threadGroups.ts
// (threadGroupEditTargets) at bd8b92385. MIT, see NOTICE.
package dev.terncode.live

import dev.terncode.feature.inbox.model.RowGroup
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.protocol.model.ShellThread
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object GroupOrders {
    /** Into [group], or out of any. The machine refuses when the thread is not in [seen] any more: a newer change stays. */
    fun set(threadId: String, group: RowGroup?, seen: RowGroup?) = NewCommand(threadId, Effect.Receipt, isUrgent = false) { commandId, _ -> json(commandId, threadId, group, seen) }

    fun json(commandId: String, threadId: String, group: RowGroup?, seen: RowGroup?): String = buildJsonObject {
        put("type", "thread.group.set")
        put("commandId", commandId)
        put("threadId", threadId)
        put("group", wire(group))
        put("expectedGroup", wire(seen))
    }.toString()

    private fun wire(g: RowGroup?): JsonElement = if (g == null) JsonNull else buildJsonObject {
        put("id", g.id)
        put("name", g.name)
        g.icon?.let { put("icon", it.json()) }
    }

    /** Every thread of the group that is not archived, those a filter hides too, with the group as the thread has it. */
    fun members(threads: Collection<ShellThread>, groupId: String): List<Pair<String, RowGroup>> =
        threads.filter { it.group?.id == groupId && it.archivedAt == null && it.deletedAt == null }.map { it.id to ShellRows.groupOf(it)!! }
}
