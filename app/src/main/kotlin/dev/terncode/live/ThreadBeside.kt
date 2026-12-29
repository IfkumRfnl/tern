// What is handed over and which workflow a thread belongs to follow T3 Code apps/mobile/src/state/use-thread-composer-state.ts
// (`pendingHandoff`) and features/threads/thread-workflow-opening.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.model.Handoff
import dev.terncode.feature.thread.model.HandoffEnd
import dev.terncode.feature.thread.model.Handoffs
import dev.terncode.feature.thread.model.WorkflowGroup
import dev.terncode.feature.thread.model.Workflows
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.thread.ThreadData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What an open thread shows that is not its own: the model picked in its composer, and the thread that started its workflow. */
internal class ThreadBeside(private val backend: Backend, private val key: ThreadKey, private val scope: CoroutineScope, private val changed: () -> Unit) : AutoCloseable {
    private data class Picked(val end: HandoffEnd, val fresh: Boolean)

    @Volatile
    private var picked: Picked? = null

    @Volatile
    var workflow: WorkflowGroup? = null
        private set

    // Of the sync thread.
    private var parent: String? = null
    private var coordinator: Subagent? = null
    private var handle: AutoCloseable? = null
    private var isOver = false

    /** Which accounts go on with each other's sessions is known only once the machine has told its configuration. */
    val watcher = object : MachineWatcher {
        private var told = emptyMap<String, String?>()

        override fun catalog(machine: Machine) {
            val now = machine.catalog.whole.list("providers").associate { it.text("instanceId").orEmpty() to it.at("continuation").text("groupKey") }
            if (now == told) return
            told = now
            changed()
        }
    }

    fun follow(composer: StateFlow<ComposerState>): AutoCloseable {
        val job = scope.launch {
            composer.map { Picked(HandoffEnd(it.run.model.instanceId, it.run.model.model), it.thread.fresh) }.distinctUntilChanged().collect {
                picked = it
                changed()
            }
        }
        return AutoCloseable { job.cancel() }
    }

    fun handoff(data: ThreadData?): Handoff? {
        val p = picked ?: return null
        val runs = data?.records?.runs ?: return null
        // The usual case costs nothing: the model stays with its account.
        if (data.rows.isEmpty() || runs.lastOrNull()?.modelSelection?.instanceId == p.end.instance && runs.size == 1) return null
        val catalog = backend.catalog(key.environmentId)
        val isOffered = catalog.catalog[ModelKey(p.end.instance, p.end.model)]?.unavailable == false
        return Handoffs.pending(
            runs, p.end.takeIf { isOffered }, p.fresh,
            isAside = { run -> data.rows.any { r -> (r.item as? UserMessageItem)?.let { it.runId == run.id && it.scheduledTaskId != null } == true } },
        ) { providerOf(catalog, it) }
    }

    /** Of the sync thread. The parent is read only by a thread that opens with a workflow's script. */
    fun look(machine: Machine, data: ThreadData?) {
        if (parent != null || isOver || data == null) return
        val lineage = data.thread.lineage ?: return
        val from = lineage.parentThreadId ?: return
        if (lineage.relationshipToParent != "subagent" || data.thread.creationSource != "provider") return
        val first = data.rows.firstNotNullOfOrNull { it.item as? UserMessageItem } ?: return
        if (!first.workflowScript && !Workflows.isScript(first.text)) return
        parent = from
        handle = machine.hub.watch(from) { state, _ ->
            val now = state.data?.records?.subagents?.lastOrNull { it.childThreadId == key.threadId }
            if (now != null && now !== coordinator) {
                coordinator = now
                val group = Workflows.group(now)
                if (group != workflow) {
                    workflow = group
                    changed()
                }
            }
        }
    }

    override fun close() = backend.on(key.environmentId, {}) {
        isOver = true
        handle?.close()
        handle = null
    }

    companion object {
        fun providerOf(catalog: ServerCatalog, instance: String): Handoffs.Provider? =
            catalog.whole.list("providers").firstOrNull { it.text("instanceId") == instance }?.let { Handoffs.Provider(it.text("driver").orEmpty(), it.at("continuation").text("groupKey")) }
    }
}
