// What `/fork` forks from is ported from T3 Code packages/client-runtime/src/state/threadDetail.ts (latestForkTargetAtom) and
// threadWorkflows.ts (canForkFromRun, canForkProjectedAssistantItem) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.text
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RunStatus
import dev.terncode.sync.thread.ThreadData
import java.util.UUID

/** The thread's last reply, as the place to fork from. */
internal class LatestFork(private val backend: Backend, private val key: ThreadKey) {
    /** A reply that came with a fork belongs to the thread it was made in. */
    data class Target(val sourceThreadId: String, val runId: String)

    private var of: ThreadData? = null
    private var target: Target? = null

    /** Read again only when the thread changed. Under the composer's lock. */
    fun target(data: ThreadData?): Target? {
        if (data !== of) {
            of = data
            target = data?.let { d -> find(d) { id -> backend.machine(key.environmentId)?.hub?.session(id)?.state?.data } }
        }
        return target
    }

    /** [opened] on the machine's thread, once it is on its way. */
    fun fork(target: Target, title: String, opened: (ThreadKey) -> Unit) {
        val to = ThreadKey(key.environmentId, "thread-${UUID.randomUUID()}")
        backend.on(key.environmentId, { backend.notice("The machine is not there") }) { machine ->
            try {
                machine.submit(Payloads.fork(to.threadId, target.sourceThreadId, target.runId, "${title.ifEmpty { "Thread" }} fork"))
                opened(to)
            } catch (_: Exception) {
                backend.notice("That could not be saved")
            }
        }
    }

    companion object {
        private val FORKABLE = setOf(RunStatus.Waiting, RunStatus.Completed, RunStatus.Interrupted, RunStatus.Failed, RunStatus.Cancelled)

        fun find(data: ThreadData, other: (String) -> ThreadData?): Target? {
            val active = activeRun(data.records.runs)
            if (active != null && active.status !in FORKABLE) return null
            val row = data.rows.lastOrNull { it.item is AssistantMessageItem && it.item.status == ItemStatus.Completed } ?: return null
            val runId = row.item.runId ?: return null
            val source = if (row.sourceThreadId.isEmpty() || row.sourceThreadId == data.thread.id) data else other(row.sourceThreadId)
            if (source?.records?.runs?.firstOrNull { it.id == runId }?.let { it.status !in FORKABLE } == true) return null
            val provider = source?.records?.providerThreads?.firstOrNull { it.id == row.item.providerThreadId }
            val can = source?.records?.providerSessions?.firstOrNull { it.id == provider?.providerSessionId }?.capabilities?.let { c -> runCatching { c.parse() }.getOrNull() }
            // Old rows outlive their session: the machine can still hand the thread over.
            val isAble = can == null || can["context"].flag("supportsFullThreadHandoff") ||
                can["threads"].flag("canForkThread") && can["threads"].flag("canForkFromTurn") && can["identity"].text("nativeThreadIds") == "strong"
            return if (isAble) Target(row.sourceThreadId.ifEmpty { data.thread.id }, runId) else null
        }
    }
}
