// The words and what can be stopped follow T3 Code apps/mobile/src/features/threads/threadAgentsPresentation.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.items
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.cards.AgentRow
import dev.terncode.feature.cards.AgentTone
import dev.terncode.feature.cards.AgentsSource
import dev.terncode.feature.cards.AgentsState
import dev.terncode.feature.cards.WorkRow
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.Subagent
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The agents and the background work of one thread, while a screen shows them. */
internal class LiveAgents(private val backend: Backend, private val key: ThreadKey) : AgentsSource, AutoCloseable {
    private val flow = MutableStateFlow(AgentsState())
    override val agents: StateFlow<AgentsState> get() = flow

    // Of the sync thread.
    private var subagents: List<Subagent> = emptyList()
    private var pending: RawJson? = null
    private val gone = GoneChildren(backend, key, ::publish)
    private var isOver = false
    private val open = ArrayList<AutoCloseable>()

    private val watcher = object : MachineWatcher {
        override fun shell(machine: Machine, state: ShellState, change: ShellChange) {
            gone.read(machine)
            if (change.everything || key.threadId in change.threads) shellChanged(state)
        }
    }

    init {
        backend.on(key.environmentId, {}) { machine ->
            if (isOver) return@on
            open += machine.watch(watcher)
            shellChanged(machine.shell)
            open += machine.hub.watch(key.threadId) { state, _ ->
                val now = state.data?.records?.subagents ?: return@watch
                if (now === subagents) return@watch
                subagents = now
                gone.of(now)
                publish()
            }
        }
    }

    private fun shellChanged(state: ShellState) {
        pending = state.data?.threads?.firstOrNull { it.id == key.threadId }?.pendingBackgroundTasks
        publish()
    }

    private fun publish() {
        flow.value = AgentsState(gone.without(subagents).sortedByDescending { it.startedAt.orEmpty() }.map(::row), tasks(pending))
    }

    private fun row(s: Subagent): AgentRow {
        val title = s.title?.trim().orEmpty().ifEmpty { s.prompt.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty() }.ifEmpty { "Subagent" }
        val detail = (if (isActive(s)) s.progress else s.result ?: s.progress).orEmpty().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(MOST)
        return AgentRow(s.id, title, detail, STATUS[s.status] ?: "", tone(s.status), s.childThreadId ?: s.remoteChild?.threadId, s.remoteChild?.label.orEmpty(), canStop(s), if (s.childThreadId == null) s.remoteChild?.environmentId.orEmpty() else "")
    }

    private fun tone(status: ItemStatus): AgentTone = when (status) {
        ItemStatus.Waiting -> AgentTone.Waiting
        ItemStatus.Completed -> AgentTone.Done
        ItemStatus.Failed -> AgentTone.Failed
        ItemStatus.Cancelled, ItemStatus.Interrupted -> AgentTone.Stopped
        else -> if (status in ACTIVE) AgentTone.Working else AgentTone.Stopped
    }

    private fun canStop(s: Subagent): Boolean {
        if (!isActive(s)) return false
        val isClaude = s.origin == "provider_native" && s.driver == "claudeAgent"
        if (s.workflow != null) return s.status == ItemStatus.Running && isClaude && !s.nativeTaskRef?.nativeId.isNullOrEmpty()
        return s.origin == "app_owned" && s.childThreadId != null || isClaude && s.runId != null && s.nativeTaskRef?.nativeId != null
    }

    private fun isActive(s: Subagent) = s.status in ACTIVE

    override suspend fun stop(id: String): String? {
        val agent = subagents.firstOrNull { it.id == id } ?: return "It is not there any more"
        return stopSubagent(backend, key.environmentId, agent)
    }

    override fun close() {
        backend.on(key.environmentId, {}) {
            isOver = true
            open.forEach(AutoCloseable::close)
            open.clear()
        }
    }

    companion object {
        private val ACTIVE = setOf(ItemStatus.Pending, ItemStatus.Running, ItemStatus.Waiting)
        private const val MOST = 200
        private val STATUS = mapOf(
            ItemStatus.Pending to "Working", ItemStatus.Running to "Working", ItemStatus.Waiting to "Waiting", ItemStatus.Completed to "Completed",
            ItemStatus.Failed to "Failed", ItemStatus.Cancelled to "Cancelled", ItemStatus.Interrupted to "Interrupted",
        )
        private val KINDS = mapOf("subagent" to "Subagent", "command" to "Command", "monitor" to "Monitor")

        fun tasks(pending: RawJson?): List<WorkRow> {
            val all = pending?.let { runCatching { it.parse() }.getOrNull() } ?: return emptyList()
            return all.items.mapNotNull { t ->
                val id = t.text("taskId") ?: return@mapNotNull null
                val kind = KINDS[t.text("kind")] ?: "Background task"
                WorkRow(id, t.words("description").ifEmpty { kind }, kind, t.text("childThreadId"))
            }
        }

        fun active(all: List<Subagent>): Int = all.count { it.status in ACTIVE }
    }
}
