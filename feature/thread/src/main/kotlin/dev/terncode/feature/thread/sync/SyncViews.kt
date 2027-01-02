package dev.terncode.feature.thread.sync

import dev.terncode.feature.thread.view.Earlier
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.ThreadView
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.protocol.model.Captain
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.sync.thread.RecordKind
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus

/** The whole of what this module asks of :core:sync. */
class SyncView(private val state: ThreadState, override val threadId: String, private val shownAs: ViewPhase? = null) : ThreadView {
    override val rows: List<TimelineRow> get() = state.data?.rows.orEmpty()
    override val runs: List<Run> get() = state.data?.records?.runs.orEmpty()
    override val subagents: List<Subagent> get() = state.data?.records?.subagents.orEmpty()
    override val requests: List<RuntimeRequest> get() = state.data?.records?.requests.orEmpty()
    override val messages: List<Message> get() = state.data?.records?.messages.orEmpty()
    override val phase: ViewPhase get() = shownAs ?: when (state.status) {
        ThreadStatus.Empty -> ViewPhase.Empty
        ThreadStatus.Cached -> ViewPhase.Cached
        ThreadStatus.Synchronizing -> ViewPhase.Synchronizing
        ThreadStatus.Live -> ViewPhase.Live
        ThreadStatus.Deleted -> ViewPhase.Deleted
    }
    override val earlier: Earlier get() = state.history.let { Earlier(it.hasMoreHistory, it.loading, it.error) }
    override val sequence: Long get() = state.sequence
    override val error: String? get() = state.error
    override val isProviderSubagent: Boolean get() = state.data?.thread?.let { it.lineage?.relationshipToParent == "subagent" && it.creationSource == "provider" } == true
    override val captain: Captain? get() = state.data?.thread?.captain
    override val starting: String? get() = state.data?.let { d -> d.records.runs.lastOrNull { it.status in GOING_ON }?.let { Starting.of(d, it) } }
}

private val GOING_ON = setOf(RunStatus.Preparing, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)

fun changeOf(change: ThreadChange): ViewChange {
    if (change.everything) return ViewChange.EVERYTHING
    return ViewChange(
        moved = change.splices.map { RowsMoved(it.at, it.removed, it.inserted) },
        replaced = change.replacedRows,
        requests = change.records.any { it.kind == RecordKind.Request },
        agents = change.records.any { it.kind == RecordKind.Subagent },
    )
}
