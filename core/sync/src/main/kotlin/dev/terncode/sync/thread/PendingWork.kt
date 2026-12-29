// Ported from T3 Code packages/client-runtime/src/state/threads.ts (reconcilePendingWork) and
// packages/shared/src/orchestrationV2PendingBackgroundWork.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.parseOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * A cached item can stay running after the server finished it, and no event will ever name it again. The server is asked
 * about each, four at a time, and only those it says are over are settled.
 */
internal class PendingWork(
    private val threadId: String,
    private val core: ThreadCore,
    private val saver: ThreadSaver,
    private val ports: SyncPorts,
    private val isOver: () -> Boolean,
) {
    private val settled = HashMap<String, TurnItem>()
    private val open = ArrayDeque<TurnItem>()
    private var waiting = 0

    fun reconcile(done: () -> Unit) {
        val asked = core.state.data?.let(::pending).orEmpty()
        if (asked.isEmpty() || isOver()) return done()
        open += asked
        ask(asked, done)
    }

    private fun ask(asked: List<TurnItem>, done: () -> Unit) {
        while (waiting < AT_ONCE && open.isNotEmpty()) {
            waiting++
            ports.transport.turnItem(threadId, open.removeFirst().id) { server ->
                waiting--
                if (isOver()) open.clear()
                if (server != null && !isWorkActive(server.status)) settled[server.id] = server
                if (waiting == 0 && open.isEmpty()) {
                    settle(asked)
                    done()
                } else ask(asked, done)
            }
        }
    }

    private fun settle(asked: List<TurnItem>) {
        if (isOver() || core.state.status == ThreadStatus.Deleted) return
        core.settle(settled)
        val data = core.state.data ?: return
        if (core.isAtRest()) return
        // What is not kept as it is shown gets the repair in the copy that is kept, with that copy's window and cursor.
        val ids = asked.mapTo(HashSet()) { it.id }
        for (item in data.items) if (item.id in ids && !isWorkActive(item.status)) settled[item.id] = item
        if (settled.isEmpty()) return
        saver.queued?.let(::repair) ?: ports.store.loadThread(threadId) { saved -> saved?.let(::repair) }
    }

    private fun repair(saved: CachedThread) {
        if (isOver()) return
        val data = ThreadCore.settled(saved.data, settled)
        if (data !== saved.data) saver.queueRepaired(CachedThread(data, saved.sequence, saved.paging))
    }

    private companion object {
        const val AT_ONCE = 4

        fun pending(data: ThreadData): List<TurnItem> {
            val rolledBack = data.records.runs.filter { it.status == RunStatus.RolledBack }.mapTo(HashSet()) { it.id }
            return data.items.filter { item ->
                (item is CommandExecutionItem || item is SubagentItem || (item is DynamicToolItem && !isPersistent(item))) &&
                    isWorkActive(item.status) && item.runId !in rolledBack
            }
        }

        private fun isPersistent(item: DynamicToolItem): Boolean =
            ((item.input?.parseOrNull() as? JsonObject)?.get("persistent") as? JsonPrimitive)?.booleanOrNull == true
    }
}
