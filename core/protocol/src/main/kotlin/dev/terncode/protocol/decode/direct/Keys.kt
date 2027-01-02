package dev.terncode.protocol.decode.direct

/**
 * Every key the decoder knows, as a number, so that a record's keys are told apart by one hash and a jump table instead of
 * by building a string for each. [NAMES] and the constants are in the same order (KeysTest).
 */
internal object Keys {
    const val ACCEPTED_LABEL = 0
    const val ACTIVE_ATTEMPT_ID = 1
    const val ACTIVE_ORDER_KEY = 2
    const val ACTIVE_PROVIDER_THREAD_ID = 3
    const val ACTIVE_RUN_ID = 4
    const val ACTIVITY_RUN_STARTED_AT = 5
    const val ACTIVITY_RUN_STATUS = 6
    const val ADDITIONS = 7
    const val AFTER_TOKEN_COUNT = 8
    const val ALLOW_CUSTOM_ANSWER = 9
    const val ANSWERS = 10
    const val APP_NAME = 11
    const val APP_RUN_ORDINAL = 12
    const val APP_THREAD_ID = 13
    const val ARCHIVED_AT = 14
    const val ATTACHMENTS = 15
    const val ATTEMPTS = 16
    const val AUTO_SETTLE_DISABLED_AT = 17
    const val BEFORE_TOKEN_COUNT = 18
    const val BLOCKED_ON_THREAD_WAIT = 19
    const val BLOCKING = 20
    const val BRANCH = 21
    const val BRANCH_PULL_REQUEST = 22
    const val CAPABILITIES = 23
    const val CAPTURED_AT = 24
    const val CHANGES = 25
    const val CHECKPOINT_ID = 26
    const val CHECKPOINT_SCOPES = 27
    const val CHECKPOINTS = 28
    const val CHILD_THREAD_ID = 29
    const val CLASS = 30
    const val CODE = 31
    const val COLUMN = 32
    const val COMPLETED_AT = 33
    const val CONTEXT = 34
    const val CONTEXT_HANDOFF_ID = 35
    const val CONTEXT_TRANSFERS = 36
    const val CONTEXT_USAGE = 37
    const val CONVERSATION_TRACE = 38
    const val COUNT = 39
    const val CREATED_AT = 40
    const val CREATED_BY = 41
    const val CREATION_SOURCE = 42
    const val CURSOR = 43
    const val CWD = 44
    const val DECISION = 45
    const val DEFAULT_MODEL_SELECTION = 46
    const val DEFAULT_THREAD_ENV_MODE = 47
    const val DEFERRED_WORK = 48
    const val DELEGATED_COMPLETION = 49
    const val DELEGATED_FROM = 50
    const val DELETED_AT = 51
    const val DELETIONS = 52
    const val DELIVERY = 53
    const val DESCRIPTION = 54
    const val DETAIL = 55
    const val DIFF_STR = 56
    const val DRIVER = 57
    const val DURATION_ANCHOR_AT = 58
    const val DURATION_MS = 59
    const val ENVIRONMENT_ID = 60
    const val EVENT = 61
    const val EXIT_CODE = 62
    const val EXTENSION_STATUSES = 63
    const val FAILURE = 64
    const val FAVICON_PATH = 65
    const val FEEDBACK = 66
    const val FEEDBACK_STATUS = 67
    const val FIELDS = 68
    const val FILE_NAME = 69
    const val FILES = 70
    const val FILES_OMITTED = 71
    const val FILES_TOTAL = 72
    const val FIRST_RUN_ORDINAL = 73
    const val FOLLOWS_THREAD_SELECTION = 74
    const val FORKED_FROM = 75
    const val FRESH_CONTEXT = 76
    const val FROM = 77
    const val FROM_MODEL_SELECTIONS = 78
    const val FROM_PROVIDER_INSTANCE_IDS = 79
    const val FROM_PROVIDER_THREAD_IDS = 80
    const val FULL_ACCESS_OVERRIDE = 81
    const val GOAL = 82
    const val GUEST_SHARE = 83
    const val HANDOFF = 84
    const val HANDOFF_STATUS = 85
    const val HAS_ACTIONABLE_PROPOSED_PLAN = 86
    const val HAS_CUSTOM_TITLE = 87
    const val HAS_MORE_HISTORY = 88
    const val HEADER = 89
    const val HINT = 90
    const val HISTORY_CURSOR = 91
    const val HISTORY_ORIGIN = 92
    const val ID = 93
    const val IDLE_COMPACTION = 94
    const val IDS = 95
    const val INITIAL_ANSWER = 96
    const val INPUT = 97
    const val INPUT_INTENT = 98
    const val INSTANCE_ID = 99
    const val INTERACTION_MODE = 100
    const val ISSUES = 101
    const val ITEM = 102
    const val ITEM_COUNT = 103
    const val ITEMS = 104
    const val KIND = 105
    const val LABEL = 106
    const val LAST_ERROR = 107
    const val LAST_ERROR_CLASS = 108
    const val LAST_ERROR_CODE = 109
    const val LAST_ORDINAL = 110
    const val LAST_VISITED_AT = 111
    const val LATEST_LOCAL_TURN_ORDINAL = 112
    const val LATEST_RUN_BACKGROUND_WAKE = 113
    const val LATEST_RUN_COMPLETED_AT = 114
    const val LATEST_RUN_ID = 115
    const val LATEST_RUN_REQUESTED_AT = 116
    const val LATEST_RUN_STARTED_AT = 117
    const val LATEST_RUN_STOP_REQUESTED = 118
    const val LATEST_USER_AUTHORED_MESSAGE_AT = 119
    const val LATEST_USER_MESSAGE_AT = 120
    const val LEVEL = 121
    const val LIMIT_RECOVERY = 122
    const val LINE = 123
    const val LINEAGE = 124
    const val LINK_ORIGIN = 125
    const val LINK_STATUS = 126
    const val LINKED_ACCESS = 127
    const val LINKED_LABEL = 128
    const val LINKED_PULL_REQUEST = 129
    const val LINKED_SENDER = 130
    const val LOCATION = 131
    const val MANUAL_CONTINUATION_OF_RUN_ID = 132
    const val MARKDOWN = 133
    const val MCP_SIGN_IN = 134
    const val MESSAGE = 135
    const val MESSAGE_ID = 136
    const val MESSAGES = 137
    const val MIME_TYPE = 138
    const val MODEL = 139
    const val MODEL_SELECTION = 140
    const val MODEL_SWITCH = 141
    const val MONITOR = 142
    const val MULTI_SELECT = 143
    const val NAME = 144
    const val NATIVE_ID = 145
    const val NATIVE_ITEM_REF = 146
    const val NATIVE_METADATA = 147
    const val NATIVE_TASK_REF = 148
    const val NATIVE_THREAD_REF = 149
    const val NEW_STR = 150
    const val NEXT_CURSOR = 151
    const val NODE_ID = 152
    const val NODES = 153
    const val NOTIFICATION = 154
    const val OCCURRED_AT = 155
    const val OLD_STR = 156
    const val OLDER_SETTLED = 157
    const val OPENS = 158
    const val OPTIONS = 159
    const val ORDINAL = 160
    const val ORDINAL_WITHIN_SCOPE = 161
    const val ORIGIN = 162
    const val OUTCOME = 163
    const val OUTPUT = 164
    const val OUTPUT_INDICATES_FAILURE = 165
    const val OUTPUT_OMITTED = 166
    const val PARENT_ITEM_ID = 167
    const val PARENT_NODE_ID = 168
    const val PARENT_SCOPE_ID = 169
    const val PARENT_THREAD_ID = 170
    const val PATH = 171
    const val PATTERN = 172
    const val PATTERNS = 173
    const val PAYLOAD = 174
    const val PENDING_BACKGROUND_TASKS = 175
    const val PENDING_GUEST_MESSAGE_COUNT = 176
    const val PENDING_RUNTIME_REQUEST = 177
    const val PHASE = 178
    const val PIN_ORDER_KEY = 179
    const val PINNED_AT = 180
    const val PLACEHOLDER = 181
    const val PLAN_ID = 182
    const val POSITION = 183
    const val PREVIEW = 184
    const val PROGRESS = 185
    const val PROJECT = 186
    const val PROJECT_ICON = 187
    const val PROJECT_ID = 188
    const val PROJECT_IDENTITIES = 189
    const val PROJECTION = 190
    const val PROJECTS = 191
    const val PROMPT = 192
    const val PROMPT_OMITTED = 193
    const val PROVIDER_INSTANCE_HISTORY = 194
    const val PROVIDER_INSTANCE_ID = 195
    const val PROVIDER_SESSION_ID = 196
    const val PROVIDER_SESSIONS = 197
    const val PROVIDER_THREAD_ID = 198
    const val PROVIDER_THREADS = 199
    const val PROVIDER_TURN_ID = 200
    const val PROVIDER_TURNS = 201
    const val PULL_REQUESTS = 202
    const val PUSH_HOOKS = 203
    const val QUESTION = 204
    const val QUESTION_ANSWER = 205
    const val QUESTIONS = 206
    const val QUEUE_HELD = 207
    const val QUEUE_POSITION = 208
    const val REASON = 209
    const val REF = 210
    const val RELATIONSHIP_TO_PARENT = 211
    const val REMOTE_CHILD = 212
    const val REPOSITORY_IDENTITY = 213
    const val REPOSITORY_PATH = 214
    const val REQUEST_ID = 215
    const val REQUEST_KIND = 216
    const val REQUESTED_ACCESS = 217
    const val REQUESTED_AT = 218
    const val REQUIRED = 219
    const val RESET_AT = 220
    const val RESOLUTION = 221
    const val RESOLVED_AT = 222
    const val RESOLVED_REPOSITORY_IDENTITY_ROOTS = 223
    const val RESPONSE_CAPABILITY = 224
    const val RESPONSE_MODE = 225
    const val RESULT = 226
    const val RESULT_OMITTED = 227
    const val RESULTS = 228
    const val RESUMABLE = 229
    const val RETRY = 230
    const val RETRYABLE = 231
    const val ROLE = 232
    const val ROLLBACK_REQUEST_ID = 233
    const val ROOT_NODE_ID = 234
    const val ROOT_THREAD_ID = 235
    const val RUN_ATTEMPT_ID = 236
    const val RUN_ID = 237
    const val RUNS = 238
    const val RUNTIME_MODE = 239
    const val RUNTIME_REQUESTS = 240
    const val SCHEDULED_TASK_ID = 241
    const val SCHEMA_VERSION = 242
    const val SCOPE_ID = 243
    const val SCRIPTS = 244
    const val SECRET_STATUS = 245
    const val SENDER_THREAD_ID = 246
    const val SEQUENCE = 247
    const val SETTLED_AT = 248
    const val SETTLED_OVERRIDE = 249
    const val SIDE_CHAT = 250
    const val SIZE_BYTES = 251
    const val SNAPSHOT = 252
    const val SNAPSHOT_SEQUENCE = 253
    const val SNIPPET = 254
    const val SNOOZED_AT = 255
    const val SNOOZED_UNTIL = 256
    const val SOURCE = 257
    const val SOURCE_ITEM_ID = 258
    const val SOURCE_PLAN_REF = 259
    const val SOURCE_POINT = 260
    const val SOURCE_PROVIDER_INSTANCE_ID = 261
    const val SOURCE_THREAD_ID = 262
    const val SOURCE_TOKEN_USAGE = 263
    const val STARTED_AT = 264
    const val STARTUP_PHASE = 265
    const val STARTUP_PHASE_THREAD_ID = 266
    const val STATUS = 267
    const val STEPS = 268
    const val STRATEGY = 269
    const val STREAMING = 270
    const val SUBAGENT_ID = 271
    const val SUBAGENTS = 272
    const val SUMMARY = 273
    const val TAGS = 274
    const val TARGET_MODEL = 275
    const val TARGET_RUN_ID = 276
    const val TARGET_THREAD_ID = 277
    const val TEXT = 278
    const val TEXT_OMITTED = 279
    const val THREAD = 280
    const val THREAD_ID = 281
    const val THREADS = 282
    const val TITLE = 283
    const val TITLE_REGENERATION = 284
    const val TO = 285
    const val TO_MODEL = 286
    const val TO_PROVIDER_INSTANCE_ID = 287
    const val TOKEN_USAGE = 288
    const val TOOL_ICON = 289
    const val TOOL_NAME = 290
    const val TOOL_NON_EXECUTION_KIND = 291
    const val TOOL_SOURCE = 292
    const val TOOL_SURFACE = 293
    const val TRACKED_FOLDERS = 294
    const val TURN_ITEMS = 295
    const val TURN_ITEMS_OMIT_LOCAL_VISIBLE = 296
    const val TYPE = 297
    const val UNRESPONSIVE_AT = 298
    const val UNSETTLED_AT = 299
    const val UPDATED_AT = 300
    const val URL = 301
    const val USAGE_LIMIT_RESET_AT = 302
    const val USER_MESSAGE_ID = 303
    const val USER_ONLY = 304
    const val VALUE = 305
    const val VERIFICATION_URL = 306
    const val VIEWED_IMAGE_PATH = 307
    const val VISIBILITY = 308
    const val VISIBLE_ITEM_COUNT = 309
    const val VISIBLE_TURN_ITEMS = 310
    const val WORK_STARTED_AT = 311
    const val WORKFLOW = 312
    const val WORKFLOW_RUN = 313
    const val WORKFLOW_SCRIPT = 314
    const val WORKFLOW_STEP = 315
    const val WORKSPACE_PREPARATION = 316
    const val WORKSPACE_ROOT = 317
    const val WORKTREE_PATH = 318
    const val STRENGTH = 319
    const val DETACHED = 320
    const val HAS_EARLIER_USER_MESSAGE = 321
    const val MIN_SELECTIONS = 322
    const val ATTEMPT_ORDINAL = 323
    const val PROMPT_DROPPED = 324
    const val RUNNING_SUBAGENT_COUNT = 325
    const val OUTPUT_SCHEMA = 326
    const val THROUGH_SEQUENCE = 327
    const val CONVERSATION_ONLY = 328
    const val GROUP = 329
    const val ICON = 330
    const val SOURCE_RUN_ID = 331
    const val LATEST_RUN_QUIET = 332
    const val OPERATION = 333
    const val SAVED_OUTPUT_PATH = 334
    const val ERROR = 335
    const val HANDOFF_BLOCKED = 336
    const val MOVED_FROM = 337
    const val CLEANUP = 338
    const val FULL_SIZE_BYTES = 339
    const val NATIVE_TURN_REF = 340
    const val TURN_TOKEN_USAGE = 341
    const val CAPTAIN = 342
    const val PROMOTED_AT = 343
    const val CAPTAIN_THREAD = 344

    val NAMES: Array<String> = arrayOf(
        "acceptedLabel", "activeAttemptId", "activeOrderKey", "activeProviderThreadId", "activeRunId", "activityRunStartedAt",
        "activityRunStatus", "additions", "afterTokenCount", "allowCustomAnswer", "answers", "appName", "appRunOrdinal", "appThreadId",
        "archivedAt", "attachments", "attempts", "autoSettleDisabledAt", "beforeTokenCount", "blockedOnThreadWait", "blocking", "branch",
        "branchPullRequest", "capabilities", "capturedAt", "changes", "checkpointId", "checkpointScopes", "checkpoints", "childThreadId",
        "class", "code", "column", "completedAt", "context", "contextHandoffId", "contextTransfers", "contextUsage", "conversationTrace",
        "count", "createdAt", "createdBy", "creationSource", "cursor", "cwd", "decision", "defaultModelSelection", "defaultThreadEnvMode",
        "deferredWork", "delegatedCompletion", "delegatedFrom", "deletedAt", "deletions", "delivery", "description", "detail", "diffStr",
        "driver", "durationAnchorAt", "durationMs", "environmentId", "event", "exitCode", "extensionStatuses", "failure", "faviconPath",
        "feedback", "feedbackStatus", "fields", "fileName", "files", "filesOmitted", "filesTotal", "firstRunOrdinal",
        "followsThreadSelection", "forkedFrom", "freshContext", "from", "fromModelSelections", "fromProviderInstanceIds",
        "fromProviderThreadIds", "fullAccessOverride", "goal", "guestShare", "handoff", "handoffStatus", "hasActionableProposedPlan",
        "hasCustomTitle", "hasMoreHistory", "header", "hint", "historyCursor", "historyOrigin", "id", "idleCompaction", "ids",
        "initialAnswer", "input", "inputIntent", "instanceId", "interactionMode", "issues", "item", "itemCount", "items", "kind", "label",
        "lastError", "lastErrorClass", "lastErrorCode", "lastOrdinal", "lastVisitedAt", "latestLocalTurnOrdinal", "latestRunBackgroundWake",
        "latestRunCompletedAt", "latestRunId", "latestRunRequestedAt", "latestRunStartedAt", "latestRunStopRequested",
        "latestUserAuthoredMessageAt", "latestUserMessageAt", "level", "limitRecovery", "line", "lineage", "linkOrigin", "linkStatus",
        "linkedAccess", "linkedLabel", "linkedPullRequest", "linkedSender", "location", "manualContinuationOfRunId", "markdown",
        "mcpSignIn", "message", "messageId", "messages", "mimeType", "model", "modelSelection", "modelSwitch", "monitor", "multiSelect",
        "name", "nativeId", "nativeItemRef", "nativeMetadata", "nativeTaskRef", "nativeThreadRef", "newStr", "nextCursor", "nodeId",
        "nodes", "notification", "occurredAt", "oldStr", "olderSettled", "opens", "options", "ordinal", "ordinalWithinScope", "origin",
        "outcome", "output", "outputIndicatesFailure", "outputOmitted", "parentItemId", "parentNodeId", "parentScopeId", "parentThreadId",
        "path", "pattern", "patterns", "payload", "pendingBackgroundTasks", "pendingGuestMessageCount", "pendingRuntimeRequest", "phase",
        "pinOrderKey", "pinnedAt", "placeholder", "planId", "position", "preview", "progress", "project", "projectIcon", "projectId",
        "projectIdentities", "projection", "projects", "prompt", "promptOmitted", "providerInstanceHistory", "providerInstanceId",
        "providerSessionId", "providerSessions", "providerThreadId", "providerThreads", "providerTurnId", "providerTurns", "pullRequests",
        "pushHooks", "question", "questionAnswer", "questions", "queueHeld", "queuePosition", "reason", "ref", "relationshipToParent",
        "remoteChild", "repositoryIdentity", "repositoryPath", "requestId", "requestKind", "requestedAccess", "requestedAt", "required",
        "resetAt", "resolution", "resolvedAt", "resolvedRepositoryIdentityRoots", "responseCapability", "responseMode", "result",
        "resultOmitted", "results", "resumable", "retry", "retryable", "role", "rollbackRequestId", "rootNodeId", "rootThreadId",
        "runAttemptId", "runId", "runs", "runtimeMode", "runtimeRequests", "scheduledTaskId", "schemaVersion", "scopeId", "scripts",
        "secretStatus", "senderThreadId", "sequence", "settledAt", "settledOverride", "sideChat", "sizeBytes", "snapshot",
        "snapshotSequence", "snippet", "snoozedAt", "snoozedUntil", "source", "sourceItemId", "sourcePlanRef", "sourcePoint",
        "sourceProviderInstanceId", "sourceThreadId", "sourceTokenUsage", "startedAt", "startupPhase", "startupPhaseThreadId", "status",
        "steps", "strategy", "streaming", "subagentId", "subagents", "summary", "tags", "targetModel", "targetRunId", "targetThreadId",
        "text", "textOmitted", "thread", "threadId", "threads", "title", "titleRegeneration", "to", "toModel", "toProviderInstanceId",
        "tokenUsage", "toolIcon", "toolName", "toolNonExecutionKind", "toolSource", "toolSurface", "trackedFolders", "turnItems",
        "turnItemsOmitLocalVisible", "type", "unresponsiveAt", "unsettledAt", "updatedAt", "url", "usageLimitResetAt", "userMessageId",
        "userOnly", "value", "verificationUrl", "viewedImagePath", "visibility", "visibleItemCount", "visibleTurnItems", "workStartedAt",
        "workflow", "workflowRun", "workflowScript", "workflowStep", "workspacePreparation", "workspaceRoot", "worktreePath",
        // Added after the sorted run: a number is never moved.
        "strength",
        "detached", "hasEarlierUserMessage",
        "minSelections",
        "attemptOrdinal", "promptDropped", "runningSubagentCount",
        "outputSchema",
        "throughSequence", "conversationOnly",
        "group",
        "icon",
        "sourceRunId",
        "latestRunQuiet",
        "operation", "savedOutputPath",
        "error",
        "handoffBlocked",
        "movedFrom",
        "cleanup", "fullSizeBytes", "nativeTurnRef", "turnTokenUsage", "captain", "promotedAt", "captainThread",
    )

    const val UNKNOWN = -1
    private const val SLOTS = 1024
    private val table = IntArray(SLOTS) { UNKNOWN }

    init {
        for (key in NAMES.indices) {
            var at = slot(NAMES[key].hashCode())
            while (table[at] != UNKNOWN) at = (at + 1) and (SLOTS - 1)
            table[at] = key
        }
    }

    private fun slot(hash: Int) = (hash xor (hash ushr 10) xor (hash ushr 20)) and (SLOTS - 1)

    /** [hash] is that of `String.hashCode` over the range. */
    fun find(s: String, start: Int, end: Int, hash: Int): Int {
        var at = slot(hash)
        while (true) {
            val key = table[at]
            if (key == UNKNOWN) return UNKNOWN
            val name = NAMES[key]
            if (name.length == end - start && s.startsWith(name, start)) return key
            at = (at + 1) and (SLOTS - 1)
        }
    }
}
