package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.model.ApprovalRequestItem
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.CheckpointItem
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.CompactionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ErrorItem
import dev.terncode.protocol.model.FeedbackRequestItem
import dev.terncode.protocol.model.FileChangeItem
import dev.terncode.protocol.model.FileSearchItem
import dev.terncode.protocol.model.ForkItem
import dev.terncode.protocol.model.HandoffItem
import dev.terncode.protocol.model.HandoffRequestItem
import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.InterruptResultItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.LinkRequestItem
import dev.terncode.protocol.model.NotificationItem
import dev.terncode.protocol.model.ProposedPlanItem
import dev.terncode.protocol.model.ReasoningItem
import dev.terncode.protocol.model.SecretRequestItem
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.SystemNoticeItem
import dev.terncode.protocol.model.ThreadCreatedItem
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TodoListItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserInputRequestItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.protocol.model.WebSearchItem

/** Reads turn items and timeline rows. An item's `type` is looked up first, then the item is read once, straight into its class. */
internal object ItemReader {
    /** Null for a type this client does not know: the item is skipped, as T3's own client does. */
    fun item(r: JsonReader): TurnItem? {
        val item = create(r.stringAhead(Keys.TYPE) ?: r.fail("an item without a type"))
        if (item == null) {
            r.skip()
            return null
        }
        r.members { if (!base(item, it, r) && !own(item, it, r)) r.skip() }
        if (item.id.isEmpty()) r.fail("an item without an id")
        return item
    }

    fun row(r: JsonReader): TimelineRow? {
        var position = 0L
        var visibility = Visibility.Unknown
        var thread = ""
        var id = ""
        var item: TurnItem? = null
        r.members {
            when (it) {
                Keys.POSITION -> position = r.longOrZero()
                Keys.VISIBILITY -> visibility = r.enum(Visibility.Codec)
                Keys.SOURCE_THREAD_ID -> thread = r.idText()
                Keys.SOURCE_ITEM_ID -> id = r.idText()
                Keys.ITEM -> item = item(r)
                else -> r.skip()
            }
        }
        return item?.let { TimelineRow(position, visibility, thread, id, it) }
    }

    private fun create(type: String): TurnItem? = when (type) {
        "user_message" -> UserMessageItem()
        "assistant_message" -> AssistantMessageItem()
        "reasoning" -> ReasoningItem()
        "proposed_plan" -> ProposedPlanItem()
        "todo_list" -> TodoListItem()
        "user_input_request" -> UserInputRequestItem()
        "file_change" -> FileChangeItem()
        "command_execution" -> CommandExecutionItem()
        "file_search" -> FileSearchItem()
        "web_search" -> WebSearchItem()
        "approval_request" -> ApprovalRequestItem()
        "checkpoint" -> CheckpointItem()
        "run_interrupt_request" -> InterruptRequestItem()
        "run_interrupt_result" -> InterruptResultItem()
        "system_notice" -> SystemNoticeItem()
        "error" -> ErrorItem()
        "compaction" -> CompactionItem()
        "handoff" -> HandoffItem()
        "fork" -> ForkItem()
        "thread_created" -> ThreadCreatedItem()
        "subagent" -> SubagentItem()
        "dynamic_tool" -> DynamicToolItem()
        "notification" -> NotificationItem()
        "secret_request" -> SecretRequestItem()
        "link_request" -> LinkRequestItem()
        "feedback_request" -> FeedbackRequestItem()
        "handoff_request" -> HandoffRequestItem()
        else -> null
    }

    private fun base(item: TurnItem, key: Int, r: JsonReader): Boolean {
        when (key) {
            Keys.ID -> item.id = r.id()
            Keys.THREAD_ID -> item.threadId = r.idText()
            Keys.RUN_ID -> item.runId = r.idOrNull()
            Keys.NODE_ID -> item.nodeId = r.idOrNull()
            Keys.PROVIDER_THREAD_ID -> item.providerThreadId = r.idOrNull()
            Keys.PROVIDER_TURN_ID -> item.providerTurnId = r.idOrNull()
            Keys.NATIVE_ITEM_REF -> item.nativeItemRef = PartReader.nativeRef(r)
            Keys.PARENT_ITEM_ID -> item.parentItemId = r.idOrNull()
            Keys.ORDINAL -> item.ordinal = r.longOrZero()
            Keys.STATUS -> item.status = r.enum(ItemStatus.Codec)
            Keys.TITLE -> item.title = r.stringOrNull()
            Keys.STARTED_AT -> item.startedAt = r.stringOrNull()
            Keys.COMPLETED_AT -> item.completedAt = r.stringOrNull()
            Keys.UPDATED_AT -> item.updatedAt = r.text()
            Keys.DEFERRED_WORK -> item.deferredWork = PartReader.deferredWork(r)
            Keys.TOOL_NON_EXECUTION_KIND -> item.toolNonExecutionKind = r.stringOrNull()
            Keys.TOOL_SURFACE -> item.toolSurface = r.stringOrNull()
            Keys.TOOL_ICON -> item.toolIcon = r.rawOrNull()
            Keys.TOOL_SOURCE -> item.toolSource = r.rawOrNull()
            else -> return false
        }
        return true
    }

    private fun own(item: TurnItem, key: Int, r: JsonReader): Boolean = when (item) {
        is AssistantMessageItem -> MessageItems.assistant(item, key, r)
        is UserMessageItem -> MessageItems.user(item, key, r)
        is ReasoningItem -> MessageItems.reasoning(item, key, r)
        is CommandExecutionItem -> WorkItems.command(item, key, r)
        is FileChangeItem -> WorkItems.fileChange(item, key, r)
        is DynamicToolItem -> WorkItems.dynamicTool(item, key, r)
        is FileSearchItem -> WorkItems.fileSearch(item, key, r)
        is WebSearchItem -> WorkItems.webSearch(item, key, r)
        is SubagentItem -> WorkItems.subagent(item, key, r)
        is ApprovalRequestItem -> RequestItems.approval(item, key, r)
        is UserInputRequestItem -> RequestItems.userInput(item, key, r)
        is SecretRequestItem -> RequestItems.secret(item, key, r)
        is LinkRequestItem -> RequestItems.link(item, key, r)
        is FeedbackRequestItem -> RequestItems.feedback(item, key, r)
        is HandoffRequestItem -> RequestItems.handoff(item, key, r)
        else -> rare(item, key, r)
    }

    private fun rare(item: TurnItem, key: Int, r: JsonReader): Boolean = when (item) {
        is ProposedPlanItem -> MessageItems.plan(item, key, r)
        is TodoListItem -> MessageItems.todo(item, key, r)
        is CheckpointItem -> WorkItems.checkpoint(item, key, r)
        is NotificationItem -> MessageItems.notification(item, key, r)
        is SystemNoticeItem -> MessageItems.notice(item, key, r)
        is ErrorItem -> MessageItems.error(item, key, r)
        is CompactionItem -> RunItems.compaction(item, key, r)
        is HandoffItem -> RunItems.handoff(item, key, r)
        is ForkItem -> RunItems.fork(item, key, r)
        is ThreadCreatedItem -> RunItems.threadCreated(item, key, r)
        is InterruptRequestItem -> RunItems.interruptRequest(item, key, r)
        is InterruptResultItem -> RunItems.interruptResult(item, key, r)
        else -> false
    }
}
