package dev.terncode.protocol.model

import dev.terncode.protocol.json.Id
import dev.terncode.protocol.json.IdListSerializer
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * One timeline entry, as a typed subset of T3's turn item. Fields the client does not read are dropped.
 * A `var` is written only while a snapshot or event is being restored, before anything else sees the item.
 */
@Serializable
sealed class TurnItem : Entity, Cloneable {
    override var id: Id = ""; internal set
    var threadId: Id = ""; internal set
    var runId: Id? = null; internal set
    var nodeId: Id? = null; internal set
    var providerThreadId: Id? = null; internal set
    var providerTurnId: Id? = null; internal set
    var nativeItemRef: NativeRef? = null; internal set
    var parentItemId: Id? = null; internal set
    var ordinal: Long = 0; internal set
    var status: ItemStatus = ItemStatus.Unknown; internal set
    var title: String? = null; internal set
    var startedAt: String? = null; internal set
    var completedAt: String? = null; internal set
    var updatedAt: String = ""; internal set
    var deferredWork: DeferredWork? = null
    var toolNonExecutionKind: String? = null; internal set
    var toolSurface: String? = null; internal set
    var toolIcon: RawJson? = null; internal set
    var toolSource: RawJson? = null; internal set

    /** For items that others already hold. */
    fun withDeferredWork(work: DeferredWork?): TurnItem = (clone() as TurnItem).also { it.deferredWork = work }
}

/** Collapsed work: [itemCount] items, loaded on demand with [cursor]. */
@Serializable
data class DeferredWork(val cursor: String, val itemCount: Int, val lastOrdinal: Long)

@Serializable @SerialName("user_message")
class UserMessageItem : TurnItem() {
    @Required var messageId: Id = ""; internal set
    @Required var text: String = ""
    var inputIntent: String = ""; internal set
    var attachments: List<Attachment> = emptyList(); internal set
    var textOmitted: Boolean = false
    var context: RawJson? = null; internal set
    var createdBy: String = ""; internal set
    var creationSource: String = ""; internal set
    var senderThreadId: Id? = null; internal set
    var scheduledTaskId: Id? = null; internal set
    var linkedSender: RawJson? = null; internal set
    var idleCompaction: String? = null; internal set
    var workflowScript: Boolean = false; internal set
    var freshContext: Boolean = false; internal set
    var modelSwitch: ModelSwitch? = null; internal set
}

@Serializable @SerialName("assistant_message")
class AssistantMessageItem : TurnItem() {
    @Required var messageId: Id = ""; internal set
    @Required var text: String = ""
    var streaming: Boolean = false; internal set
    var phase: String? = null; internal set
    var delivery: String? = null; internal set
    var textOmitted: Boolean = false
    var attachments: List<Attachment> = emptyList(); internal set
}

@Serializable @SerialName("reasoning")
class ReasoningItem : TurnItem() {
    @Required var text: String = ""; internal set
    var streaming: Boolean = false; internal set
}

@Serializable @SerialName("proposed_plan")
class ProposedPlanItem : TurnItem() {
    @Required var planId: Id = ""; internal set
    @Required var markdown: String = ""; internal set
    var streaming: Boolean = false; internal set
}

@Serializable @SerialName("todo_list")
class TodoListItem : TurnItem() {
    @Required var planId: Id = ""; internal set
    var steps: List<PlanStep> = emptyList(); internal set
    var explanation: String? = null; internal set
}

@Serializable @SerialName("user_input_request")
class UserInputRequestItem : TurnItem() {
    @Required var requestId: Id = ""; internal set
    var questions: List<Question> = emptyList(); internal set
    var questionAnswer: RawJson? = null; internal set
    var responseMode: String? = null; internal set
}

@Serializable @SerialName("file_change")
class FileChangeItem : TurnItem() {
    @Required var fileName: String = ""; internal set
    var additions: Int? = null; internal set
    var deletions: Int? = null; internal set
    var diffStr: String? = null; internal set
    var oldStr: String? = null; internal set
    var newStr: String? = null; internal set
    var changes: RawJson? = null; internal set
    /** What a tool without [changes] did to the one file: create, edit, delete or move. */
    var operation: String? = null; internal set
}

@Serializable @SerialName("command_execution")
class CommandExecutionItem : TurnItem() {
    @Required var input: String = ""; internal set
    /** What the provider says the command is for. */
    var description: String? = null; internal set
    /** Where the whole output is on the machine, when the provider gave only its beginning. */
    var savedOutputPath: String? = null; internal set

    /** [savedOutputPath] was in the item, null or not: its output is only a beginning. */
    @Transient
    var outputCut: Boolean = false; internal set
    var output: String? = null; internal set
    var exitCode: Int? = null; internal set
    var outputOmitted: Boolean = false; internal set
    var outputIndicatesFailure: Boolean = false; internal set
    var monitor: Boolean = false; internal set
}

@Serializable @SerialName("file_search")
class FileSearchItem : TurnItem() {
    var pattern: String? = null; internal set
    var results: List<FileSearchResult> = emptyList(); internal set
}

@Serializable @SerialName("web_search")
class WebSearchItem : TurnItem() {
    var patterns: List<String> = emptyList(); internal set
    var results: List<WebSearchResult> = emptyList(); internal set
}

@Serializable @SerialName("approval_request")
class ApprovalRequestItem : TurnItem() {
    @Required var requestId: Id = ""; internal set
    @Required var requestKind: String = ""; internal set
    var prompt: String? = null; internal set
    var reason: String? = null; internal set
    var fullAccessOverride: String? = null; internal set
    var appName: String? = null; internal set
    var pushHooks: RawJson? = null; internal set
    var options: RawJson? = null; internal set
}

@Serializable @SerialName("checkpoint")
class CheckpointItem : TurnItem() {
    @Required var checkpointId: Id = ""; internal set
    @Required var scopeId: Id = ""; internal set
    var files: List<CheckpointFile> = emptyList()
    var filesTotal: CheckpointFileTotals? = null
    var filesOmitted: Boolean = false
}

@Serializable @SerialName("run_interrupt_request")
class InterruptRequestItem : TurnItem() {
    @Required var message: String = ""; internal set
    var unresponsiveAt: String? = null; internal set
}

@Serializable @SerialName("run_interrupt_result")
class InterruptResultItem : TurnItem() {
    @Required var message: String = ""; internal set
}

@Serializable @SerialName("system_notice")
class SystemNoticeItem : TurnItem() {
    @Required var message: String = ""; internal set
    var level: String? = null; internal set
    var mcpSignIn: RawJson? = null; internal set

    /** On a captain's marker: the thread it took over or gave back. */
    var captainThread: RawJson? = null; internal set
}

@Serializable @SerialName("error")
class ErrorItem : TurnItem() {
    @Required var failure: Failure = Failure(); internal set
    var retry: RawJson? = null; internal set
}

@Serializable @SerialName("compaction")
class CompactionItem : TurnItem() {
    var driver: String? = null; internal set
    var summary: String? = null; internal set
    var beforeTokenCount: Long? = null; internal set
    var afterTokenCount: Long? = null; internal set
}

@Serializable @SerialName("handoff")
class HandoffItem : TurnItem() {
    @Required var contextHandoffId: Id = ""; internal set
    var strategy: String = ""; internal set
    var toModel: String? = null; internal set
    var summary: String? = null; internal set
    @Serializable(IdListSerializer::class) var fromProviderThreadIds: List<String> = emptyList(); internal set
    @Serializable(IdListSerializer::class) var fromProviderInstanceIds: List<String> = emptyList(); internal set
    var toProviderInstanceId: Id? = null; internal set
    var fromModelSelections: List<ModelSelection> = emptyList(); internal set
}

@Serializable @SerialName("fork")
class ForkItem : TurnItem() {
    @Required var targetThreadId: Id = ""; internal set
    var source: RawJson? = null; internal set
}

@Serializable @SerialName("thread_created")
class ThreadCreatedItem : TurnItem() {
    @Required var targetThreadId: Id = ""; internal set
    var targetRunId: Id? = null; internal set
    var targetModel: String = ""; internal set
}

@Serializable @SerialName("subagent")
class SubagentItem : TurnItem() {
    @Required var subagentId: Id = ""; internal set
    var origin: String = ""; internal set
    var driver: String = ""; internal set
    var providerInstanceId: Id = ""; internal set
    var childThreadId: Id? = null; internal set
    var remoteChild: RemoteChild? = null; internal set
    var prompt: String = ""
    var progress: String? = null; internal set
    var result: String? = null
    var promptOmitted: Boolean = false
    var resultOmitted: Boolean = false
}

@Serializable @SerialName("dynamic_tool")
class DynamicToolItem : TurnItem() {
    var toolName: String? = null; internal set
    var input: RawJson? = null; internal set
    var output: RawJson? = null; internal set
    var outputOmitted: Boolean = false; internal set
    var viewedImagePath: String? = null; internal set
}

@Serializable @SerialName("notification")
class NotificationItem : TurnItem() {
    @Required var summary: String = ""; internal set
    var detail: String? = null; internal set
    var source: RawJson? = null; internal set
    var sourceRunId: Id? = null; internal set
    var outcome: String? = null; internal set
}

@Serializable @SerialName("secret_request")
class SecretRequestItem : TurnItem() {
    @Required var label: String = ""; internal set
    @Required var reason: String = ""; internal set
    @Required var secretStatus: String = ""; internal set
    var url: String? = null; internal set
    var placeholder: String? = null; internal set
    var fields: RawJson? = null; internal set

    /** `file`: the agent's commands can read it. */
    var delivery: String? = null; internal set
}

@Serializable @SerialName("link_request")
class LinkRequestItem : TurnItem() {
    @Required var reason: String = ""; internal set
    @Required var linkStatus: String = ""; internal set
    var url: String? = null; internal set
    var environmentId: Id? = null; internal set
    var label: String? = null; internal set
    var hint: String? = null; internal set
    var requestedAccess: String? = null; internal set
    var linkedLabel: String? = null; internal set
    var linkedAccess: String? = null; internal set
    var failure: String? = null; internal set
}

/** The agent asks for its thread to go on on another machine; the machine it names is a suggestion. */
@Serializable @SerialName("handoff_request")
class HandoffRequestItem : TurnItem() {
    @Required var handoffStatus: String = ""; internal set
    var environmentId: Id? = null; internal set
    var label: String? = null; internal set
    var projectId: Id? = null; internal set
    var acceptedLabel: String? = null; internal set
}

@Serializable @SerialName("feedback_request")
class FeedbackRequestItem : TurnItem() {
    @Required var feedbackStatus: String = ""; internal set
    var preview: RawJson? = null; internal set
    var conversationTrace: RawJson? = null; internal set
}

/** A type this client does not know. T3's own client skips these and advances its cursor. */
@Serializable
class UnknownItem : TurnItem()
