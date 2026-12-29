package dev.terncode.protocol.decode

import dev.terncode.protocol.json.IdScope
import dev.terncode.protocol.json.IdTableException
import dev.terncode.protocol.json.JsonScan
import dev.terncode.protocol.json.JsonScanException
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.*
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer

/**
 * The hand-written way (plan 2.7): walks the snapshot's text, finds each item's `type`, and decodes only that
 * item's substring with its concrete generated serializer. No tree is built.
 */
object TypeFirstDecoder : ThreadDecoder() {
    /** Every item type this client models. */
    internal val itemTypes: Map<String, KSerializer<out TurnItem>> = mapOf(
        "user_message" to UserMessageItem.serializer(), "assistant_message" to AssistantMessageItem.serializer(),
        "reasoning" to ReasoningItem.serializer(), "proposed_plan" to ProposedPlanItem.serializer(),
        "todo_list" to TodoListItem.serializer(), "user_input_request" to UserInputRequestItem.serializer(),
        "file_change" to FileChangeItem.serializer(), "command_execution" to CommandExecutionItem.serializer(),
        "file_search" to FileSearchItem.serializer(), "web_search" to WebSearchItem.serializer(),
        "approval_request" to ApprovalRequestItem.serializer(), "checkpoint" to CheckpointItem.serializer(),
        "run_interrupt_request" to InterruptRequestItem.serializer(), "run_interrupt_result" to InterruptResultItem.serializer(),
        "system_notice" to SystemNoticeItem.serializer(), "error" to ErrorItem.serializer(),
        "compaction" to CompactionItem.serializer(), "handoff" to HandoffItem.serializer(), "fork" to ForkItem.serializer(),
        "thread_created" to ThreadCreatedItem.serializer(), "subagent" to SubagentItem.serializer(),
        "dynamic_tool" to DynamicToolItem.serializer(), "notification" to NotificationItem.serializer(),
        "secret_request" to SecretRequestItem.serializer(), "link_request" to LinkRequestItem.serializer(),
        "feedback_request" to FeedbackRequestItem.serializer(), "handoff_request" to HandoffRequestItem.serializer(),
    )

    override fun snapshot(text: String): ThreadSnapshot {
        var sequence = -1L
        var cursor: String? = null
        var more: Boolean? = null
        var ordinal: Long? = null
        var omitted = false
        var projection: ThreadProjection? = null
        JsonScan.walkFields(text, 0) { ks, ke, vs ->
            if (JsonScan.regionEquals(text, ks, ke, "projection")) {
                val walker = ProjectionWalker(text)
                val end = walker.walk(vs)
                projection = walker.result()
                return@walkFields end
            }
            val end = JsonScan.endOfValue(text, vs)
            when {
                JsonScan.regionEquals(text, ks, ke, "snapshotSequence") -> sequence = text.substring(vs, end).toLong()
                JsonScan.regionEquals(text, ks, ke, "historyCursor") -> cursor = JsonScan.plainString(text, vs, end)
                JsonScan.regionEquals(text, ks, ke, "hasMoreHistory") -> more = text.startsWith("true", vs)
                JsonScan.regionEquals(text, ks, ke, "latestLocalTurnOrdinal") -> ordinal = text.substring(vs, end).toLongOrNull()
                JsonScan.regionEquals(text, ks, ke, "turnItemsOmitLocalVisible") -> omitted = text.startsWith("true", vs)
            }
            end
        }
        if (sequence < 0) throw JsonScanException("snapshot without snapshotSequence")
        return ThreadSnapshot(sequence, projection ?: throw JsonScanException("snapshot without projection")).apply {
            historyCursor = cursor
            hasMoreHistory = more
            latestLocalTurnOrdinal = ordinal
            turnItemsOmitLocalVisible = omitted
        }
    }

    /** Reads the type by walking the item's keys, which puts it at about the 15th. */
    override fun turnItem(text: String, start: Int, end: Int): TurnItem {
        JsonScan.forEachField(text, start) { ks, ke, vs, ve ->
            if (JsonScan.regionEquals(text, ks, ke, "type")) {
                val serializer = JsonScan.plainString(text, vs, ve)?.let(itemTypes::get) ?: return UnknownItem()
                return ProtocolJson.plain.decodeFromString(serializer, text.substring(start, end))
            }
            true
        }
        return UnknownItem()
    }

    private class ProjectionWalker(private val text: String) {
        private var thread: AppThread? = null
        private val read = ThreadProjection(AppThread())
        private val items = ArrayList<TurnItem>()
        private val rows = ArrayList<TimelineRow>()

        fun walk(start: Int): Int = JsonScan.walkFields(text, start) { ks, ke, vs -> field(text.substring(ks, ke), vs) }

        fun result() = ThreadProjection.build(thread ?: throw JsonScanException("projection without thread")) {
            work(read.runs, read.attempts, read.nodes, read.subagents)
            providers(read.providerSessions, read.providerThreads, read.providerTurns, read.contextTransfers)
            content(read.runtimeRequests, read.messages, read.checkpointScopes, read.checkpoints)
            timeline(items, rows, read.updatedAt)
        }.also { it.plans = read.plans }

        /** Handles the member whose value starts at [vs] and returns the value's end. */
        private fun field(key: String, vs: Int): Int {
            when (key) {
                "turnItems" -> return JsonScan.walkElements(text, vs) { s -> JsonScan.endOfValue(text, s).also { e -> items.add(turnItem(text, s, e)) } }
                "visibleTurnItems" -> return JsonScan.walkElements(text, vs) { s -> row(s) }
            }
            val end = JsonScan.endOfValue(text, vs)
            when (key) {
                "thread" -> thread = decode(AppThread.serializer(), vs, end)
                "runs" -> read.runs = list(Run.serializer(), vs, end)
                "messages" -> read.messages = list(Message.serializer(), vs, end)
                "runtimeRequests" -> read.runtimeRequests = list(RuntimeRequest.serializer(), vs, end)
                "plans" -> read.plans = list(Plan.serializer(), vs, end)
                "subagents" -> read.subagents = list(Subagent.serializer(), vs, end)
                "checkpoints" -> read.checkpoints = list(Checkpoint.serializer(), vs, end)
                "updatedAt" -> read.updatedAt = JsonScan.plainString(text, vs, end).orEmpty()
                else -> rest(key, vs, end)
            }
            return end
        }

        private fun rest(key: String, vs: Int, end: Int) {
            when (key) {
                "attempts" -> read.attempts = list(RunAttempt.serializer(), vs, end)
                "nodes" -> read.nodes = list(ExecutionNode.serializer(), vs, end)
                "providerSessions" -> read.providerSessions = list(ProviderSession.serializer(), vs, end)
                "providerThreads" -> read.providerThreads = list(ProviderThread.serializer(), vs, end)
                "providerTurns" -> read.providerTurns = list(ProviderTurn.serializer(), vs, end)
                "checkpointScopes" -> read.checkpointScopes = list(CheckpointScope.serializer(), vs, end)
                "contextTransfers" -> read.contextTransfers = list(ContextTransfer.serializer(), vs, end)
            }
        }

        private fun row(start: Int): Int {
            var position = 0L
            var visibility = Visibility.Unknown
            var thread = ""
            var itemId = ""
            var item: TurnItem? = null
            val end = JsonScan.walkFields(text, start) { ks, ke, vs ->
                val ve = JsonScan.endOfValue(text, vs)
                when {
                    JsonScan.regionEquals(text, ks, ke, "position") -> position = text.substring(vs, ve).toLong()
                    JsonScan.regionEquals(text, ks, ke, "visibility") -> visibility = decode(Visibility.Codec, vs, ve)
                    JsonScan.regionEquals(text, ks, ke, "sourceThreadId") -> thread = id(vs, ve)
                    JsonScan.regionEquals(text, ks, ke, "sourceItemId") -> itemId = id(vs, ve)
                    JsonScan.regionEquals(text, ks, ke, "item") -> item = turnItem(text, vs, ve)
                }
                ve
            }
            item?.let { rows.add(TimelineRow(position, visibility, thread, itemId, it)) }
            return end
        }

        private fun id(start: Int, end: Int): String {
            JsonScan.plainString(text, start, end)?.let { return it }
            val table = IdScope.table()
            val index = text.substring(start, end).toIntOrNull()
            if (table == null || index == null || index !in table.indices) throw IdTableException("bad id at $start")
            return table[index]
        }

        private fun <T> list(serializer: KSerializer<T>, start: Int, end: Int): List<T> = decode(ListSerializer(serializer), start, end)

        private fun <T> decode(serializer: DeserializationStrategy<T>, start: Int, end: Int): T =
            ProtocolJson.plain.decodeFromString(serializer, text.substring(start, end))
    }
}
