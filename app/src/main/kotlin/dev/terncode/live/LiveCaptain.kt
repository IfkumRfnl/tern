// The rows, their groups and their order follow T3 Code packages/client-runtime/src/state/captain.ts (captainThreadGroup, orderCaptainRows,
// sharedCaptainModel, captainRowRemoval) and apps/mobile/src/features/threads/ThreadAgentsSheet.tsx at b8e36dc67 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.cards.CaptainAsk
import dev.terncode.feature.cards.CaptainGroup
import dev.terncode.feature.cards.CaptainThread
import dev.terncode.feature.cards.CaptainThreads
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.CaptainState
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.protocol.model.Captains
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.ModelSelection
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.Subagent
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The threads a captain runs, while a screen shows them: those the machine lists, each with its own below it, and from the captain's
 * record of its agents those that it lists no more (a finished one settles by itself) and those on other machines.
 */
internal class LiveCaptain(private val backend: Backend, private val key: ThreadKey) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flow = MutableStateFlow(CaptainThreads())
    val threads: StateFlow<CaptainThreads> get() = flow

    /** What they ask, in full. */
    private val asked = CaptainAsks(backend, key, scope)

    // Of the sync thread.
    private var subagents: List<Subagent> = emptyList()
    private val gone = GoneChildren(backend, key) { backend.on(key.environmentId, {}, ::read) }
    private var isOver = false
    private val open = ArrayList<AutoCloseable>()

    init {
        backend.on(key.environmentId, {}) { machine ->
            if (isOver) return@on
            open += machine.watch(object : MachineWatcher {
                override fun shell(machine: Machine, state: ShellState, change: ShellChange) {
                    gone.read(machine)
                    read(machine)
                }
            })
            open += machine.hub.watch(key.threadId) { state, _ ->
                val now = state.data?.records?.subagents ?: return@watch
                if (now === subagents) return@watch
                subagents = now
                gone.of(now)
                backend.on(key.environmentId, {}, ::read)
            }
            read(machine)
        }
        scope.launch { combine(asked.asks, backend.inbox.captains) { _, _ -> }.collect { backend.on(key.environmentId, {}, ::read) } }
    }

    private fun read(machine: Machine) {
        if (isOver) return
        val captain = backend.inbox.captains.value.captains[key]
        flow.value = rowsOf(key, captain, asked.asks.value, machine.shell.data?.threads.orEmpty(), gone.without(subagents), backend.inbox::shell) { environmentId, model ->
            backend.catalog(environmentId).catalog[ModelKey(model.instanceId, model.model)]?.name ?: model.model
        }
    }

    override fun close() {
        scope.cancel()
        backend.on(key.environmentId, {}) {
            isOver = true
            open.forEach(AutoCloseable::close)
            open.clear()
        }
    }

    companion object {
        private const val MOST = 300

        /** [all]: the threads of the captain's machine. [agents]: what the captain has on record. [shell]: of a thread on any machine. */
        fun rowsOf(
            key: ThreadKey, captain: CaptainState?, asks: List<CaptainAsk>, all: List<ShellThread>, agents: List<Subagent>,
            shell: (ThreadKey) -> ShellThread?, modelName: (environmentId: String, ModelSelection) -> String,
        ): CaptainThreads {
            val asking = captain?.asking.orEmpty().map { it.key }
            val children = all.filter { it.archivedAt == null && it.deletedAt == null }.groupBy { it.lineage?.parentThreadId }
            val listed = all.mapTo(HashSet()) { it.id }

            fun asked(at: ThreadKey, row: CaptainThread): CaptainThread {
                if (at !in asking) return row
                return row.copy(group = CaptainGroup.NeedsYou, status = "Needs you", asks = true, detail = asks.firstOrNull { it.environmentId == at.environmentId && it.threadId == at.threadId }?.words.orEmpty().take(MOST))
            }

            fun tree(t: ShellThread, depth: Int, seen: Set<String>): List<CaptainThread> {
                val below = children[t.id].orEmpty().filter { Captains.isRunBy(it, t.id) && it.id !in seen }.sortedByDescending { it.updatedAt }.flatMap { tree(it, depth + 1, seen + t.id) }
                val (group, status) = groupOf(t)
                val row = CaptainThread(
                    t.id, t.title.ifEmpty { "Untitled thread" }, group, status, if (group == CaptainGroup.Failed) first(t.lastError) else "", modelName(key.environmentId, t.modelSelection),
                    ShellRows.millis(t.latestRunStartedAt), if (isGoing(group)) 0 else ShellRows.millis(t.latestRunCompletedAt), depth = depth, pull = pullLinks(key.environmentId, t.projectId, t.pullRequests).firstOrNull()?.key?.number ?: 0,
                    canLeave = Captains.canLeave(t, key.threadId), canDelete = !isGoing(group) && below.all { it.canDelete },
                ).let { if (!isGoing(it.group) && it.to == 0L) it.copy(from = 0) else it }
                return listOf(asked(ThreadKey(key.environmentId, t.id), row)) + below
            }

            fun rowOf(s: Subagent): CaptainThread {
                val (group, status) = when (s.status) {
                    ItemStatus.Running, ItemStatus.Pending -> CaptainGroup.Working to "Working"
                    ItemStatus.Waiting -> CaptainGroup.Waiting to "Waiting"
                    ItemStatus.Failed -> CaptainGroup.Failed to "Failed"
                    ItemStatus.Completed -> CaptainGroup.Done to "Completed"
                    ItemStatus.Cancelled -> CaptainGroup.Stopped to "Cancelled"
                    else -> CaptainGroup.Stopped to "Interrupted"
                }
                val there = s.remoteChild.takeIf { s.childThreadId == null }
                val at = ThreadKey(there?.environmentId ?: key.environmentId, s.childThreadId ?: there?.threadId.orEmpty())
                val to = if (isGoing(group)) 0 else ShellRows.millis(s.completedAt)
                val row = CaptainThread(
                    at.threadId, s.title?.trim().orEmpty().ifEmpty { first(s.prompt) }.ifEmpty { "Untitled thread" }, group, status, if (group == CaptainGroup.Failed) first(s.result) else "",
                    s.modelSelection?.let { modelName(at.environmentId, it) }.orEmpty(), if (isGoing(group) || to > 0) ShellRows.millis(s.startedAt) else 0, to, there?.environmentId.orEmpty(), there?.label.orEmpty(),
                    canLeave = there != null && shell(at)?.let(Captains::linkedCaptain) == key.environmentId to key.threadId,
                )
                return asked(at, row)
            }

            val live = children[key.threadId].orEmpty().filter { Captains.isRunBy(it, key.threadId) }.map { it.updatedAt to tree(it, 0, setOf(key.threadId)) }
            val rest = agents.filter { it.childThreadId == null && it.remoteChild != null || it.childThreadId != null && it.childThreadId !in listed }.map { it.updatedAt to listOf(rowOf(it)) }
            val rows = (live + rest).sortedByDescending { it.first }.map { it.second }.sortedBy { tree -> tree.minOf { it.group.ordinal } }.flatten()
            val model = rows.firstOrNull()?.model?.takeIf { one -> one.isNotEmpty() && rows.all { it.model == one } }
            return CaptainThreads(listOfNotNull(captain?.work?.counts?.words?.ifEmpty { null }, model).joinToString(" · "), if (model == null) rows else rows.map { it.copy(model = "") })
        }

        private fun isGoing(group: CaptainGroup) = group == CaptainGroup.Working || group == CaptainGroup.Waiting

        private fun first(text: String?) = text.orEmpty().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(MOST)

        private fun groupOf(t: ShellThread): Pair<CaptainGroup, String> = when (t.activityRunStatus?.let { RunStatus.Codec.of(it) } ?: t.status) {
            RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting, RunStatus.Running -> if (t.blockedOnThreadWait) CaptainGroup.Waiting to "Waiting" else CaptainGroup.Working to "Working"
            RunStatus.Waiting -> CaptainGroup.Waiting to "Waiting"
            RunStatus.Failed -> CaptainGroup.Failed to "Failed"
            RunStatus.Interrupted -> CaptainGroup.Stopped to "Interrupted"
            RunStatus.Cancelled -> CaptainGroup.Stopped to "Cancelled"
            RunStatus.Idle -> CaptainGroup.Done to "Idle"
            else -> CaptainGroup.Done to "Completed"
        }
    }
}
