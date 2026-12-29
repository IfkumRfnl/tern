package dev.terncode.live

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.DEFAULT_INTERACTION_MODE
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SubagentBar
import dev.terncode.feature.composer.sync.PendingRequests
import dev.terncode.feature.composer.sync.Selections
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus

/** What a thread's composer reads of the thread. */
internal class ComposerSeen(
    val run: RunSettings? = null,
    val isRunning: Boolean = false,
    val hasRuns: Boolean = false,
    val requests: List<PendingRequest> = emptyList(),
    val interactionMode: String = DEFAULT_INTERACTION_MODE,
    val isLive: Boolean = false,
    val folder: String? = null,
    val canSteer: Boolean = true,
    val subagent: SubagentBar? = null,
    val isArchived: Boolean = false,
) {
    companion object {
        fun of(backend: Backend, key: ThreadKey, state: ThreadState, steering: Steering): ComposerSeen {
            val data = state.data ?: return ComposerSeen()
            return ComposerSeen(
                Selections.of(data.thread.modelSelection)?.let { RunSettings(it, Selections.access(data.thread.runtimeMode.wire) ?: Access.Ask) },
                activeRun(data.records.runs) != null, data.records.runs.isNotEmpty(),
                PendingRequests.of(data.records.requests, data.items, backend.inbox.row(key)?.project?.name.orEmpty()),
                data.thread.interactionMode.ifEmpty { DEFAULT_INTERACTION_MODE }, state.status == ThreadStatus.Live,
                data.thread.worktreePath ?: backend.projectPath(key.environmentId, data.thread.projectId),
                steering.canSteer(data),
                subagentBarOf(data, key.environmentId),
                isArchived = data.thread.archivedAt != null,
            )
        }
    }
}
