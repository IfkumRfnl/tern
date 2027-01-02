package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.model.*

// The fields each item type adds to the base. A function reads the value of a key it knows and returns whether it did.

private inline fun known(read: () -> Unit): Boolean {
    read()
    return true
}

internal object MessageItems {
    fun user(i: UserMessageItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.MESSAGE_ID -> i.messageId = r.idText()
            Keys.TEXT -> i.text = r.string()
            Keys.INPUT_INTENT -> i.inputIntent = r.text()
            Keys.ATTACHMENTS -> i.attachments = r.list { PartReader.attachment(r) }
            Keys.TEXT_OMITTED -> i.textOmitted = r.boolean()
            Keys.CONTEXT -> i.context = r.rawOrNull()
            Keys.CREATED_BY -> i.createdBy = r.text()
            Keys.CREATION_SOURCE -> i.creationSource = r.text()
            Keys.SENDER_THREAD_ID -> i.senderThreadId = r.idOrNull()
            Keys.SCHEDULED_TASK_ID -> i.scheduledTaskId = r.idOrNull()
            Keys.LINKED_SENDER -> i.linkedSender = r.rawOrNull()
            Keys.IDLE_COMPACTION -> i.idleCompaction = r.stringOrNull()
            Keys.WORKFLOW_SCRIPT -> i.workflowScript = r.boolean()
            Keys.FRESH_CONTEXT -> i.freshContext = r.boolean()
            Keys.MODEL_SWITCH -> i.modelSwitch = PartReader.modelSwitch(r)
            else -> return false
        }
    }

    fun assistant(i: AssistantMessageItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.MESSAGE_ID -> i.messageId = r.idText()
            Keys.TEXT -> i.text = r.string()
            Keys.STREAMING -> i.streaming = r.boolean()
            Keys.PHASE -> i.phase = r.stringOrNull()
            Keys.DELIVERY -> i.delivery = r.stringOrNull()
            Keys.TEXT_OMITTED -> i.textOmitted = r.boolean()
            Keys.ATTACHMENTS -> i.attachments = r.list { PartReader.attachment(r) }
            else -> return false
        }
    }

    fun reasoning(i: ReasoningItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.TEXT -> i.text = r.string()
            Keys.STREAMING -> i.streaming = r.boolean()
            else -> return false
        }
    }

    fun plan(i: ProposedPlanItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.PLAN_ID -> i.planId = r.idText()
            Keys.MARKDOWN -> i.markdown = r.string()
            Keys.STREAMING -> i.streaming = r.boolean()
            else -> return false
        }
    }

    fun todo(i: TodoListItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.PLAN_ID -> i.planId = r.idText()
            Keys.STEPS -> i.steps = r.list { PartReader.planStep(r) }
            else -> return false
        }
    }

    fun notification(i: NotificationItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.SUMMARY -> i.summary = r.text()
            Keys.DETAIL -> i.detail = r.stringOrNull()
            Keys.SOURCE -> i.source = r.rawOrNull()
            Keys.SOURCE_RUN_ID -> i.sourceRunId = r.idOrNull()
            Keys.OUTCOME -> i.outcome = r.stringOrNull()
            else -> return false
        }
    }

    fun notice(i: SystemNoticeItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.MESSAGE -> i.message = r.text()
            Keys.LEVEL -> i.level = r.stringOrNull()
            Keys.MCP_SIGN_IN -> i.mcpSignIn = r.rawOrNull()
            Keys.CAPTAIN_THREAD -> i.captainThread = r.rawOrNull()
            else -> return false
        }
    }

    fun error(i: ErrorItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.FAILURE -> i.failure = PartReader.failure(r)
            Keys.RETRY -> i.retry = r.rawOrNull()
            else -> return false
        }
    }
}

internal object WorkItems {
    fun command(i: CommandExecutionItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.INPUT -> i.input = r.string()
            Keys.DESCRIPTION -> i.description = r.stringOrNull()
            Keys.SAVED_OUTPUT_PATH -> {
                i.savedOutputPath = r.stringOrNull()
                i.outputCut = true
            }
            Keys.OUTPUT -> i.output = r.stringOrNull()
            Keys.EXIT_CODE -> i.exitCode = r.intOrNull()
            Keys.OUTPUT_OMITTED -> i.outputOmitted = r.boolean()
            Keys.OUTPUT_INDICATES_FAILURE -> i.outputIndicatesFailure = r.boolean()
            Keys.MONITOR -> i.monitor = r.boolean()
            else -> return false
        }
    }

    fun fileChange(i: FileChangeItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.FILE_NAME -> i.fileName = r.text()
            Keys.ADDITIONS -> i.additions = r.intOrNull()
            Keys.DELETIONS -> i.deletions = r.intOrNull()
            Keys.DIFF_STR -> i.diffStr = r.stringOrNull()
            Keys.OLD_STR -> i.oldStr = r.stringOrNull()
            Keys.NEW_STR -> i.newStr = r.stringOrNull()
            Keys.CHANGES -> i.changes = r.rawOrNull()
            Keys.OPERATION -> i.operation = r.stringOrNull()
            else -> return false
        }
    }

    fun dynamicTool(i: DynamicToolItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.TOOL_NAME -> i.toolName = r.stringOrNull()
            Keys.INPUT -> i.input = r.rawOrNull()
            Keys.OUTPUT -> i.output = r.rawOrNull()
            Keys.OUTPUT_OMITTED -> i.outputOmitted = r.boolean()
            Keys.VIEWED_IMAGE_PATH -> i.viewedImagePath = r.stringOrNull()
            else -> return false
        }
    }

    fun fileSearch(i: FileSearchItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.PATTERN -> i.pattern = r.stringOrNull()
            Keys.RESULTS -> i.results = r.list { PartReader.fileSearchResult(r) }
            else -> return false
        }
    }

    fun webSearch(i: WebSearchItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.PATTERNS -> i.patterns = r.list { r.string() }
            Keys.RESULTS -> i.results = r.list { PartReader.webSearchResult(r) }
            else -> return false
        }
    }

    fun subagent(i: SubagentItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.SUBAGENT_ID -> i.subagentId = r.idText()
            Keys.ORIGIN -> i.origin = r.text()
            Keys.DRIVER -> i.driver = r.text()
            Keys.PROVIDER_INSTANCE_ID -> i.providerInstanceId = r.idText()
            Keys.CHILD_THREAD_ID -> i.childThreadId = r.idOrNull()
            Keys.REMOTE_CHILD -> i.remoteChild = PartReader.remoteChild(r)
            Keys.PROMPT -> i.prompt = r.text()
            Keys.PROGRESS -> i.progress = r.stringOrNull()
            Keys.RESULT -> i.result = r.stringOrNull()
            Keys.PROMPT_OMITTED -> i.promptOmitted = r.boolean()
            Keys.RESULT_OMITTED -> i.resultOmitted = r.boolean()
            else -> return false
        }
    }

    fun checkpoint(i: CheckpointItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.CHECKPOINT_ID -> i.checkpointId = r.idText()
            Keys.SCOPE_ID -> i.scopeId = r.idText()
            Keys.FILES -> i.files = r.list { PartReader.checkpointFile(r) }
            Keys.FILES_TOTAL -> i.filesTotal = PartReader.fileTotals(r)
            Keys.FILES_OMITTED -> i.filesOmitted = r.boolean()
            else -> return false
        }
    }
}

internal object RequestItems {
    fun approval(i: ApprovalRequestItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.REQUEST_ID -> i.requestId = r.idText()
            Keys.REQUEST_KIND -> i.requestKind = r.text()
            Keys.PROMPT -> i.prompt = r.stringOrNull()
            Keys.REASON -> i.reason = r.stringOrNull()
            Keys.FULL_ACCESS_OVERRIDE -> i.fullAccessOverride = r.stringOrNull()
            Keys.APP_NAME -> i.appName = r.stringOrNull()
            Keys.PUSH_HOOKS -> i.pushHooks = r.rawOrNull()
            Keys.OPTIONS -> i.options = r.rawOrNull()
            else -> return false
        }
    }

    fun userInput(i: UserInputRequestItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.REQUEST_ID -> i.requestId = r.idText()
            Keys.QUESTIONS -> i.questions = r.list { PartReader.question(r) }
            Keys.QUESTION_ANSWER -> i.questionAnswer = r.rawOrNull()
            Keys.RESPONSE_MODE -> i.responseMode = r.stringOrNull()
            else -> return false
        }
    }

    fun secret(i: SecretRequestItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.LABEL -> i.label = r.text()
            Keys.REASON -> i.reason = r.text()
            Keys.SECRET_STATUS -> i.secretStatus = r.text()
            Keys.URL -> i.url = r.stringOrNull()
            Keys.PLACEHOLDER -> i.placeholder = r.stringOrNull()
            Keys.FIELDS -> i.fields = r.rawOrNull()
            Keys.DELIVERY -> i.delivery = r.stringOrNull()
            else -> return false
        }
    }

    fun link(i: LinkRequestItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.REASON -> i.reason = r.text()
            Keys.LINK_STATUS -> i.linkStatus = r.text()
            Keys.URL -> i.url = r.stringOrNull()
            Keys.ENVIRONMENT_ID -> i.environmentId = r.idOrNull()
            Keys.LABEL -> i.label = r.stringOrNull()
            Keys.HINT -> i.hint = r.stringOrNull()
            Keys.REQUESTED_ACCESS -> i.requestedAccess = r.stringOrNull()
            Keys.LINKED_LABEL -> i.linkedLabel = r.stringOrNull()
            Keys.LINKED_ACCESS -> i.linkedAccess = r.stringOrNull()
            Keys.FAILURE -> i.failure = r.stringOrNull()
            else -> return false
        }
    }

    fun handoff(i: HandoffRequestItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.HANDOFF_STATUS -> i.handoffStatus = r.text()
            Keys.ENVIRONMENT_ID -> i.environmentId = r.idOrNull()
            Keys.LABEL -> i.label = r.stringOrNull()
            Keys.PROJECT_ID -> i.projectId = r.idOrNull()
            Keys.ACCEPTED_LABEL -> i.acceptedLabel = r.stringOrNull()
            else -> return false
        }
    }

    fun feedback(i: FeedbackRequestItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.FEEDBACK_STATUS -> i.feedbackStatus = r.text()
            Keys.PREVIEW -> i.preview = r.rawOrNull()
            Keys.CONVERSATION_TRACE -> i.conversationTrace = r.rawOrNull()
            else -> return false
        }
    }
}

internal object RunItems {
    fun compaction(i: CompactionItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.DRIVER -> i.driver = r.stringOrNull()
            Keys.SUMMARY -> i.summary = r.stringOrNull()
            Keys.BEFORE_TOKEN_COUNT -> i.beforeTokenCount = r.longOrNull()
            Keys.AFTER_TOKEN_COUNT -> i.afterTokenCount = r.longOrNull()
            else -> return false
        }
    }

    fun handoff(i: HandoffItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.CONTEXT_HANDOFF_ID -> i.contextHandoffId = r.idText()
            Keys.STRATEGY -> i.strategy = r.text()
            Keys.TO_MODEL -> i.toModel = r.stringOrNull()
            Keys.SUMMARY -> i.summary = r.stringOrNull()
            Keys.FROM_PROVIDER_THREAD_IDS -> i.fromProviderThreadIds = r.list { r.id() }
            Keys.FROM_PROVIDER_INSTANCE_IDS -> i.fromProviderInstanceIds = r.list { r.id() }
            Keys.TO_PROVIDER_INSTANCE_ID -> i.toProviderInstanceId = r.idOrNull()
            Keys.FROM_MODEL_SELECTIONS -> i.fromModelSelections = r.list { PartReader.modelSelection(r) }
            else -> return false
        }
    }

    fun fork(i: ForkItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.TARGET_THREAD_ID -> i.targetThreadId = r.idText()
            Keys.SOURCE -> i.source = r.rawOrNull()
            else -> return false
        }
    }

    fun threadCreated(i: ThreadCreatedItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.TARGET_THREAD_ID -> i.targetThreadId = r.idText()
            Keys.TARGET_RUN_ID -> i.targetRunId = r.idOrNull()
            Keys.TARGET_MODEL -> i.targetModel = r.text()
            else -> return false
        }
    }

    fun interruptRequest(i: InterruptRequestItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.MESSAGE -> i.message = r.text()
            Keys.UNRESPONSIVE_AT -> i.unresponsiveAt = r.stringOrNull()
            else -> return false
        }
    }

    fun interruptResult(i: InterruptResultItem, key: Int, r: JsonReader): Boolean = known {
        when (key) {
            Keys.MESSAGE -> i.message = r.text()
            else -> return false
        }
    }
}
