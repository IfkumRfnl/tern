package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.CheckpointScope
import dev.terncode.protocol.model.ContextTransfer
import dev.terncode.protocol.model.Entity
import dev.terncode.protocol.model.ExecutionNode
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.ProviderSession
import dev.terncode.protocol.model.ProviderThread
import dev.terncode.protocol.model.ProviderTurn
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.Role
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunAttempt
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.RuntimeMode
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent

/** Reads the records of a projection, one function per record. The fields are those of the model classes. */
internal object RecordReader {
    /** A record without an id is refused: the reducer could not keep it apart from others. */
    private inline fun <T : Entity> JsonReader.record(of: T, field: T.(key: Int) -> Unit): T {
        members { of.field(it) }
        if (of.id.isEmpty()) fail("a record without an id")
        return of
    }

    fun thread(r: JsonReader): AppThread = r.record(AppThread()) { if (!identity(it, r) && !place(it, r) && !moments(it, r)) r.skip() }

    private fun AppThread.identity(key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.ID -> id = r.id()
            Keys.PROJECT_ID -> projectId = r.id()
            Keys.TITLE -> title = r.text()
            Keys.PROVIDER_INSTANCE_ID -> providerInstanceId = r.idText()
            Keys.MODEL_SELECTION -> modelSelection = PartReader.modelSelection(r)
            Keys.RUNTIME_MODE -> runtimeMode = r.enum(RuntimeMode.Codec)
            Keys.INTERACTION_MODE -> interactionMode = r.text()
            Keys.CREATION_SOURCE -> creationSource = r.text()
            Keys.ACTIVE_PROVIDER_THREAD_ID -> activeProviderThreadId = r.idOrNull()
            Keys.HISTORY_ORIGIN -> historyOrigin = r.rawOrNull()
            Keys.LINK_ORIGIN -> linkOrigin = r.rawOrNull()
            Keys.DELEGATED_FROM -> delegatedFrom = r.rawOrNull()
            Keys.WORKFLOW_RUN -> workflowRun = r.rawOrNull()
            Keys.LINEAGE -> lineage = PartReader.lineage(r)
            Keys.FORKED_FROM -> forkedFrom = r.rawOrNull()
            else -> return false
        }
        return true
    }

    private fun AppThread.place(key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.BRANCH -> branch = r.stringOrNull()
            Keys.WORKTREE_PATH -> worktreePath = r.stringOrNull()
            Keys.LINKED_PULL_REQUEST -> linkedPullRequest = r.rawOrNull()
            Keys.PULL_REQUESTS -> pullRequests = r.rawOrNull()
            Keys.BRANCH_PULL_REQUEST -> branchPullRequest = r.rawOrNull()
            Keys.ISSUES -> issues = r.rawOrNull()
            Keys.LIMIT_RECOVERY -> limitRecovery = r.rawOrNull()
            Keys.GUEST_SHARE -> guestShare = r.rawOrNull()
            Keys.PIN_ORDER_KEY -> pinOrderKey = r.stringOrNull()
            Keys.ACTIVE_ORDER_KEY -> activeOrderKey = r.stringOrNull()
            Keys.TAGS -> tags = r.list { r.string() }
            Keys.OPENS -> opens = r.rawOrNull()
            Keys.TITLE_REGENERATION -> titleRegeneration = r.rawOrNull()
            Keys.CAPTAIN -> captain = captain(r)
            Keys.ROLLBACK_REQUEST_ID -> rollbackRequestId = r.idOrNull()
            else -> return false
        }
        return true
    }

    private fun AppThread.moments(key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.CREATED_AT -> createdAt = r.text()
            Keys.UPDATED_AT -> updatedAt = r.text()
            Keys.ARCHIVED_AT -> archivedAt = r.stringOrNull()
            Keys.SETTLED_OVERRIDE -> settledOverride = r.stringOrNull()
            Keys.SETTLED_AT -> settledAt = r.stringOrNull()
            Keys.UNSETTLED_AT -> unsettledAt = r.stringOrNull()
            Keys.SNOOZED_UNTIL -> snoozedUntil = r.stringOrNull()
            Keys.SNOOZED_AT -> snoozedAt = r.stringOrNull()
            Keys.PINNED_AT -> pinnedAt = r.stringOrNull()
            Keys.AUTO_SETTLE_DISABLED_AT -> autoSettleDisabledAt = r.stringOrNull()
            Keys.LAST_VISITED_AT -> lastVisitedAt = r.stringOrNull()
            Keys.DELETED_AT -> deletedAt = r.stringOrNull()
            else -> return false
        }
        return true
    }

    fun run(r: JsonReader): Run = r.record(Run()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.THREAD_ID -> threadId = r.idText()
            Keys.ORDINAL -> ordinal = r.longOrZero()
            Keys.PROVIDER_INSTANCE_ID -> providerInstanceId = r.idText()
            Keys.MODEL_SELECTION -> modelSelection = PartReader.modelSelection(r)
            Keys.PROVIDER_THREAD_ID -> providerThreadId = r.idOrNull()
            Keys.USER_MESSAGE_ID -> userMessageId = r.idOrNull()
            Keys.ROOT_NODE_ID -> rootNodeId = r.idOrNull()
            Keys.ACTIVE_ATTEMPT_ID -> activeAttemptId = r.idOrNull()
            Keys.STATUS -> status = r.enum(RunStatus.Codec)
            Keys.QUEUE_POSITION -> queuePosition = r.intOrNull()
            Keys.QUEUE_HELD -> queueHeld = r.boolean()
            Keys.REQUESTED_AT -> requestedAt = r.text()
            Keys.STARTED_AT -> startedAt = r.stringOrNull()
            Keys.COMPLETED_AT -> completedAt = r.stringOrNull()
            Keys.CHECKPOINT_ID -> checkpointId = r.idOrNull()
            Keys.CONTEXT_HANDOFF_ID -> contextHandoffId = r.idOrNull()
            Keys.MANUAL_CONTINUATION_OF_RUN_ID -> manualContinuationOfRunId = r.idOrNull()
            Keys.WORK_STARTED_AT -> workStartedAt = r.stringOrNull()
            Keys.SOURCE_PLAN_REF -> sourcePlanRef = r.rawOrNull()
            Keys.WORKSPACE_PREPARATION -> workspacePreparation = r.rawOrNull()
            Keys.FRESH_CONTEXT -> freshContext = r.boolean()
            Keys.OUTPUT_SCHEMA -> outputSchema = r.rawOrNull()
            else -> r.skip()
        }
    }

    fun attempt(r: JsonReader): RunAttempt = r.record(RunAttempt()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.RUN_ID -> runId = r.idText()
            Keys.ATTEMPT_ORDINAL -> attemptOrdinal = r.longOrZero()
            Keys.REASON -> reason = r.text()
            Keys.ROOT_NODE_ID -> rootNodeId = r.idOrNull()
            Keys.PROVIDER_TURN_ID -> providerTurnId = r.idOrNull()
            Keys.STATUS -> status = r.text()
            Keys.STARTED_AT -> startedAt = r.stringOrNull()
            Keys.COMPLETED_AT -> completedAt = r.stringOrNull()
            else -> r.skip()
        }
    }

    fun node(r: JsonReader): ExecutionNode = r.record(ExecutionNode()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.RUN_ID -> runId = r.idOrNull()
            Keys.PARENT_NODE_ID -> parentNodeId = r.idOrNull()
            Keys.ROOT_NODE_ID -> rootNodeId = r.idOrNull()
            Keys.KIND -> kind = r.text()
            Keys.STATUS -> status = r.text()
            Keys.STARTED_AT -> startedAt = r.stringOrNull()
            Keys.COMPLETED_AT -> completedAt = r.stringOrNull()
            else -> r.skip()
        }
    }

    fun message(r: JsonReader): Message = r.record(Message()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.THREAD_ID -> threadId = r.idText()
            Keys.RUN_ID -> runId = r.idOrNull()
            Keys.ROLE -> role = r.enum(Role.Codec)
            Keys.TEXT -> text = r.string()
            Keys.CONTEXT -> context = r.rawOrNull()
            Keys.ATTACHMENTS -> attachments = r.list { PartReader.attachment(r) }
            Keys.STREAMING -> streaming = r.boolean()
            Keys.CREATED_AT -> createdAt = r.text()
            Keys.UPDATED_AT -> updatedAt = r.text()
            Keys.CREATED_BY -> createdBy = r.text()
            Keys.CREATION_SOURCE -> creationSource = r.text()
            Keys.NOTIFICATION -> notification = r.rawOrNull()
            Keys.DELEGATED_COMPLETION -> delegatedCompletion = r.rawOrNull()
            Keys.SENDER_THREAD_ID -> senderThreadId = r.idOrNull()
            Keys.LINKED_SENDER -> linkedSender = r.rawOrNull()
            Keys.SCHEDULED_TASK_ID -> scheduledTaskId = r.idOrNull()
            Keys.IDLE_COMPACTION -> idleCompaction = r.stringOrNull()
            Keys.WORKFLOW_SCRIPT -> workflowScript = r.boolean()
            Keys.FOLLOWS_THREAD_SELECTION -> followsThreadSelection = r.boolean()
            else -> r.skip()
        }
    }

    fun request(r: JsonReader): RuntimeRequest = r.record(RuntimeRequest()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.NODE_ID -> nodeId = r.idOrNull()
            Keys.PROVIDER_TURN_ID -> providerTurnId = r.idOrNull()
            Keys.KIND -> kind = r.text()
            Keys.STATUS -> status = r.enum(RequestStatus.Codec)
            Keys.RESPONSE_CAPABILITY -> responseCapability = r.rawOrNull()
            Keys.CREATED_AT -> createdAt = r.text()
            Keys.RESOLVED_AT -> resolvedAt = r.stringOrNull()
            Keys.DECISION -> decision = r.stringOrNull()
            Keys.FEEDBACK -> feedback = r.stringOrNull()
            Keys.ANSWERS -> answers = r.rawOrNull()
            else -> r.skip()
        }
    }

    fun subagent(r: JsonReader): Subagent = r.record(Subagent()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.THREAD_ID -> threadId = r.idText()
            Keys.RUN_ID -> runId = r.idOrNull()
            Keys.PARENT_NODE_ID -> parentNodeId = r.idOrNull()
            Keys.ORIGIN -> origin = r.text()
            Keys.DRIVER -> driver = r.text()
            Keys.PROVIDER_INSTANCE_ID -> providerInstanceId = r.idText()
            Keys.CHILD_THREAD_ID -> childThreadId = r.idOrNull()
            Keys.REMOTE_CHILD -> remoteChild = PartReader.remoteChild(r)
            Keys.NATIVE_TASK_REF -> nativeTaskRef = PartReader.nativeRef(r)
            Keys.PROMPT -> prompt = r.text()
            Keys.TITLE -> title = r.stringOrNull()
            Keys.MODEL -> model = r.stringOrNull()
            Keys.MODEL_SELECTION -> modelSelection = if (r.isNull()) null else PartReader.modelSelection(r)
            Keys.STATUS -> status = r.enum(ItemStatus.Codec)
            Keys.PROGRESS -> progress = r.stringOrNull()
            Keys.WORKFLOW -> workflow = r.rawOrNull()
            Keys.RESULT -> result = r.stringOrNull()
            Keys.STARTED_AT -> startedAt = r.stringOrNull()
            Keys.COMPLETED_AT -> completedAt = r.stringOrNull()
            Keys.UPDATED_AT -> updatedAt = r.text()
            Keys.PROMPT_OMITTED -> promptOmitted = r.boolean()
            Keys.RESULT_OMITTED -> resultOmitted = r.boolean()
            else -> r.skip()
        }
    }

    fun checkpoint(r: JsonReader): Checkpoint = r.record(Checkpoint()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.SCOPE_ID -> scopeId = r.idText()
            Keys.RUN_ID -> runId = r.idOrNull()
            Keys.NODE_ID -> nodeId = r.idOrNull()
            Keys.ORDINAL_WITHIN_SCOPE -> ordinalWithinScope = r.int()
            Keys.APP_RUN_ORDINAL -> appRunOrdinal = r.intOrNull()
            Keys.REF -> ref = r.text()
            Keys.STATUS -> status = r.text()
            Keys.FILES -> files = r.list { PartReader.checkpointFile(r) }
            Keys.FILES_TOTAL -> filesTotal = PartReader.fileTotals(r)
            Keys.CAPTURED_AT -> capturedAt = r.text()
            Keys.CONVERSATION_ONLY -> conversationOnly = r.boolean()
            else -> r.skip()
        }
    }

    fun scope(r: JsonReader): CheckpointScope = r.record(CheckpointScope()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.RUN_ID -> runId = r.idOrNull()
            Keys.KIND -> kind = r.text()
            Keys.CWD -> cwd = r.text()
            Keys.LABEL -> label = r.stringOrNull()
            Keys.REPOSITORY_PATH -> repositoryPath = r.stringOrNull()
            Keys.PARENT_SCOPE_ID -> parentScopeId = r.idOrNull()
            else -> r.skip()
        }
    }

    fun session(r: JsonReader): ProviderSession = r.record(ProviderSession()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.DRIVER -> driver = r.text()
            Keys.PROVIDER_INSTANCE_ID -> providerInstanceId = r.idText()
            Keys.STATUS -> status = r.text()
            Keys.MODEL -> model = r.stringOrNull()
            Keys.CAPABILITIES -> capabilities = r.rawOrNull()
            Keys.EXTENSION_STATUSES -> extensionStatuses = r.rawOrNull()
            Keys.STARTUP_PHASE -> startupPhase = r.stringOrNull()
            Keys.STARTUP_PHASE_THREAD_ID -> startupPhaseThreadId = r.idOrNull()
            Keys.LAST_ERROR -> lastError = r.stringOrNull()
            else -> r.skip()
        }
    }

    fun providerThread(r: JsonReader): ProviderThread = r.record(ProviderThread()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.DRIVER -> driver = r.text()
            Keys.PROVIDER_INSTANCE_ID -> providerInstanceId = r.idText()
            Keys.PROVIDER_SESSION_ID -> providerSessionId = r.idOrNull()
            Keys.APP_THREAD_ID -> appThreadId = r.idOrNull()
            Keys.NATIVE_THREAD_REF -> nativeThreadRef = r.rawOrNull()
            Keys.STATUS -> status = r.text()
            Keys.FIRST_RUN_ORDINAL -> firstRunOrdinal = r.longOrNull()
            Keys.PENDING_BACKGROUND_TASKS -> pendingBackgroundTasks = r.rawOrNull()
            Keys.CONTEXT_USAGE -> contextUsage = r.rawOrNull()
            Keys.UPDATED_AT -> updatedAt = r.text()
            Keys.NATIVE_METADATA -> nativeMetadata = r.rawOrNull()
            Keys.GOAL -> goal = r.rawOrNull()
            else -> r.skip()
        }
    }

    fun providerTurn(r: JsonReader): ProviderTurn = r.record(ProviderTurn()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.PROVIDER_THREAD_ID -> providerThreadId = r.idText()
            Keys.RUN_ATTEMPT_ID -> runAttemptId = r.idOrNull()
            Keys.ORDINAL -> ordinal = r.longOrZero()
            Keys.STATUS -> status = r.text()
            Keys.TOKEN_USAGE -> tokenUsage = r.rawOrNull()
            Keys.PROMPT_DROPPED -> promptDropped = r.boolean()
            Keys.COMPLETED_AT -> completedAt = r.stringOrNull()
            Keys.NATIVE_TURN_REF -> nativeTurnRef = r.rawOrNull()
            Keys.TURN_TOKEN_USAGE -> turnTokenUsage = r.rawOrNull()
            else -> r.skip()
        }
    }

    fun transfer(r: JsonReader): ContextTransfer = r.record(ContextTransfer()) {
        when (it) {
            Keys.ID -> id = r.id()
            Keys.TYPE -> type = r.text()
            Keys.STATUS -> status = r.text()
            Keys.SOURCE_THREAD_ID -> sourceThreadId = r.idOrNull()
            Keys.TARGET_THREAD_ID -> targetThreadId = r.idOrNull()
            Keys.SOURCE_POINT -> sourcePoint = r.rawOrNull()
            Keys.SOURCE_PROVIDER_INSTANCE_ID -> sourceProviderInstanceId = r.idOrNull()
            Keys.SOURCE_TOKEN_USAGE -> sourceTokenUsage = r.rawOrNull()
            Keys.RESOLUTION -> resolution = r.rawOrNull()
            Keys.ERROR -> error = r.stringOrNull()
            else -> r.skip()
        }
    }
}
