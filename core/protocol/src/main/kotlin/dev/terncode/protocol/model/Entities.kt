package dev.terncode.protocol.model

import dev.terncode.protocol.json.Id
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/** A record of a projection. The setters are for the decoders and the restore step, before anything else sees it. */
interface Entity {
    val id: String
}

/** Nested in records, so its ids are plain strings even with an id table. */
@Serializable
data class ModelSelection(val instanceId: String = "", val model: String = "", val options: RawJson? = null)

@Serializable
data class Lineage(
    val parentThreadId: String? = null,
    val relationshipToParent: String? = null,
    val rootThreadId: String? = null,
    val sideChat: Boolean = false,
    val workflowStep: Boolean = false,
)

@Serializable
class AppThread : Entity, Cloneable {
    @Required override var id: Id = ""; internal set
    @Required var projectId: Id = ""; internal set
    var title: String = ""; internal set
    var providerInstanceId: Id = ""; internal set
    var modelSelection: ModelSelection = ModelSelection(); internal set
    var runtimeMode: RuntimeMode = RuntimeMode.Unknown; internal set
    var interactionMode: String = ""; internal set
    var branch: String? = null; internal set
    var worktreePath: String? = null; internal set
    var linkedPullRequest: RawJson? = null; internal set
    var pullRequests: RawJson? = null; internal set
    var branchPullRequest: RawJson? = null; internal set
    var issues: RawJson? = null; internal set
    var activeProviderThreadId: Id? = null; internal set
    var historyOrigin: RawJson? = null; internal set
    var linkOrigin: RawJson? = null; internal set
    var delegatedFrom: RawJson? = null; internal set
    var workflowRun: RawJson? = null; internal set
    var lineage: Lineage? = null; internal set
    var forkedFrom: RawJson? = null; internal set
    var creationSource: String = ""; internal set
    var createdAt: String = ""; internal set
    var updatedAt: String = ""; internal set
    var archivedAt: String? = null; internal set
    var settledOverride: String? = null; internal set
    var settledAt: String? = null; internal set
    var unsettledAt: String? = null; internal set
    var snoozedUntil: String? = null; internal set
    var snoozedAt: String? = null; internal set
    var limitRecovery: RawJson? = null; internal set
    var guestShare: RawJson? = null; internal set
    var pinnedAt: String? = null; internal set
    var autoSettleDisabledAt: String? = null; internal set
    var pinOrderKey: String? = null; internal set
    var activeOrderKey: String? = null; internal set
    var tags: List<String> = emptyList(); internal set
    var lastVisitedAt: String? = null; internal set
    var opens: RawJson? = null; internal set
    var titleRegeneration: RawJson? = null; internal set
    var captain: Captain? = null; internal set

    /** The last rollback that was asked for. What one takes away is in no history (docs/decisions/011). */
    var rollbackRequestId: Id? = null; internal set
    var deletedAt: String? = null; internal set

    fun withActiveProviderThread(id: String): AppThread = copy { activeProviderThreadId = id }

    /** A visit without [opens] keeps the ones there (`orchestrationV2.ts` applyOrchestrationV2ThreadVisit). */
    fun withVisit(lastVisitedAt: String?, opens: RawJson?): AppThread = copy {
        this.lastVisitedAt = lastVisitedAt
        if (opens != null) this.opens = opens
    }

    fun withPullRequests(links: RawJson): AppThread = copy { pullRequests = links }

    private inline fun copy(change: AppThread.() -> Unit): AppThread = (clone() as AppThread).apply(change)
}

@Serializable
class Run : Entity {
    @Required override var id: Id = ""; internal set
    @Required var threadId: Id = ""; internal set
    var ordinal: Long = 0; internal set
    var providerInstanceId: Id = ""; internal set
    var modelSelection: ModelSelection = ModelSelection(); internal set
    var providerThreadId: Id? = null; internal set
    var userMessageId: Id? = null; internal set
    var rootNodeId: Id? = null; internal set
    var activeAttemptId: Id? = null; internal set
    var status: RunStatus = RunStatus.Unknown; internal set
    var queuePosition: Int? = null; internal set
    var queueHeld: Boolean = false; internal set
    var requestedAt: String = ""; internal set
    var startedAt: String? = null; internal set
    var completedAt: String? = null; internal set
    var checkpointId: Id? = null; internal set
    var contextHandoffId: Id? = null; internal set
    var manualContinuationOfRunId: Id? = null; internal set
    var workStartedAt: String? = null; internal set
    var sourcePlanRef: RawJson? = null; internal set
    var workspacePreparation: RawJson? = null; internal set
    var freshContext: Boolean = false; internal set
    /** A result the run was asked to give; such a run needs its own turn and is never steered in. */
    var outputSchema: RawJson? = null; internal set
}

@Serializable
class RunAttempt : Entity {
    @Required override var id: Id = ""; internal set
    @Required var runId: Id = ""; internal set
    var attemptOrdinal: Long = 0; internal set
    var reason: String = ""; internal set
    var rootNodeId: Id? = null; internal set
    var providerTurnId: Id? = null; internal set
    var status: String = ""; internal set
    var startedAt: String? = null; internal set
    var completedAt: String? = null; internal set
}

@Serializable
class ExecutionNode : Entity {
    @Required override var id: Id = ""; internal set
    var runId: Id? = null; internal set
    var parentNodeId: Id? = null; internal set
    var rootNodeId: Id? = null; internal set
    var kind: String = ""; internal set
    var status: String = ""; internal set
    var startedAt: String? = null; internal set
    var completedAt: String? = null; internal set
}

@Serializable
class Message : Entity {
    @Required override var id: Id = ""; internal set
    @Required var threadId: Id = ""; internal set
    var runId: Id? = null; internal set
    var role: Role = Role.Unknown; internal set
    var text: String = ""; internal set
    var context: RawJson? = null; internal set
    var attachments: List<Attachment> = emptyList(); internal set
    var streaming: Boolean = false; internal set
    var createdAt: String = ""; internal set
    var updatedAt: String = ""; internal set
    var createdBy: String = ""; internal set
    var creationSource: String = ""; internal set
    var notification: RawJson? = null; internal set
    var delegatedCompletion: RawJson? = null; internal set
    var senderThreadId: Id? = null; internal set
    var linkedSender: RawJson? = null; internal set
    var scheduledTaskId: Id? = null; internal set
    var idleCompaction: String? = null; internal set
    var workflowScript: Boolean = false; internal set
    var followsThreadSelection: Boolean = false; internal set

    companion object {
        /** The message that [item] stands for, or null where it is none or its text was left out (T3's `messageFromHistoryTurnItem`). */
        fun of(item: TurnItem): Message? = when (item) {
            is UserMessageItem -> if (item.textOmitted) null else from(item, item.messageId, Role.User, item.text, item.attachments).apply {
                createdBy = item.createdBy
                creationSource = item.creationSource
                context = item.context
                scheduledTaskId = item.scheduledTaskId
                senderThreadId = item.senderThreadId
                linkedSender = item.linkedSender
                idleCompaction = item.idleCompaction
                workflowScript = item.workflowScript
            }
            is AssistantMessageItem -> if (item.textOmitted) null else from(item, item.messageId, Role.Assistant, item.text, item.attachments).apply {
                streaming = item.streaming
                createdBy = "agent"
                creationSource = "provider"
            }
            else -> null
        }

        private fun from(item: TurnItem, messageId: Id, role: Role, text: String, attachments: List<Attachment>) = Message().apply {
            id = messageId
            threadId = item.threadId
            runId = item.runId
            this.role = role
            this.text = text
            this.attachments = attachments
            createdAt = item.startedAt ?: item.updatedAt
            updatedAt = item.updatedAt
        }
    }
}

@Serializable
class RuntimeRequest : Entity {
    @Required override var id: Id = ""; internal set
    var nodeId: Id? = null; internal set
    var providerTurnId: Id? = null; internal set
    var kind: String = ""; internal set
    var status: RequestStatus = RequestStatus.Unknown; internal set
    var responseCapability: RawJson? = null; internal set
    var createdAt: String = ""; internal set
    var resolvedAt: String? = null; internal set
    var decision: String? = null; internal set
    var feedback: String? = null; internal set
    var answers: RawJson? = null; internal set
}

@Serializable
class Plan : Entity {
    @Required override var id: Id = ""; internal set
    @Required var threadId: Id = ""; internal set
    var kind: String = ""; internal set
    var status: String = ""; internal set
    var steps: List<PlanStep> = emptyList(); internal set
    var runId: Id? = null; internal set
    var markdown: String? = null; internal set
}

@Serializable
class Subagent : Entity {
    @Required override var id: Id = ""; internal set
    @Required var threadId: Id = ""; internal set
    var runId: Id? = null; internal set
    var parentNodeId: Id? = null; internal set
    var origin: String = ""; internal set
    var driver: String = ""; internal set
    var providerInstanceId: Id = ""; internal set
    var childThreadId: Id? = null; internal set
    var remoteChild: RemoteChild? = null; internal set
    var nativeTaskRef: NativeRef? = null; internal set
    var prompt: String = ""
    var title: String? = null; internal set
    var model: String? = null; internal set
    var modelSelection: ModelSelection? = null; internal set
    var status: ItemStatus = ItemStatus.Unknown; internal set
    var progress: String? = null; internal set
    var workflow: RawJson? = null; internal set
    var result: String? = null
    var startedAt: String? = null; internal set
    var completedAt: String? = null; internal set
    var updatedAt: String = ""; internal set
    var promptOmitted: Boolean = false
    var resultOmitted: Boolean = false
}

@Serializable
class Checkpoint : Entity {
    @Required override var id: Id = ""; internal set
    @Required var scopeId: Id = ""; internal set
    var runId: Id? = null; internal set
    var nodeId: Id? = null; internal set
    var ordinalWithinScope: Int = 0; internal set
    var appRunOrdinal: Int? = null; internal set
    var ref: String = ""; internal set
    var status: String = ""; internal set
    var files: List<CheckpointFile> = emptyList(); internal set
    var filesTotal: CheckpointFileTotals? = null; internal set
    var capturedAt: String = ""; internal set

    /** It keeps only the conversation: a rewind to it can go back in the thread, not in the files (T3 #49762). */
    var conversationOnly: Boolean = false; internal set
}

@Serializable
class CheckpointScope : Entity {
    @Required override var id: Id = ""; internal set
    var runId: Id? = null; internal set
    var kind: String = ""; internal set
    var cwd: String = ""; internal set
    var label: String? = null; internal set
    var repositoryPath: String? = null; internal set
    var parentScopeId: Id? = null; internal set
}
