package dev.terncode.protocol.decode

import dev.terncode.protocol.json.IdScope
import dev.terncode.protocol.json.IdTable
import dev.terncode.protocol.json.JsonScan
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.AppThread
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.EventPayload
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Plan
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.ThreadSnapshot
import dev.terncode.protocol.model.ThreadStreamItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UnknownItem
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/** Decodes one value of a thread stream. Safe to call from several threads. */
abstract class ThreadDecoder {
    protected abstract fun snapshot(text: String): ThreadSnapshot

    protected abstract fun turnItem(text: String, start: Int, end: Int): TurnItem

    /** For HTTP bodies, which have no `kind`, as for stream values. */
    fun decodeSnapshot(text: String): ThreadSnapshot {
        val table = IdTable.read(ProtocolJson.plain, text)
        val decoded = try {
            IdScope.with(table) { snapshot(text) }
        } catch (e: SerializationException) {
            if (table == null) throw e
            expandedSnapshot(text)
        }
        return decoded.also(::dropUnknown)
    }

    fun decode(text: String): ThreadStreamItem {
        val head = Head.of(text)
        return when (head.kind) {
            "synchronized" -> ThreadStreamItem.Synchronized
            "snapshot" -> ThreadStreamItem.Snapshot(decodeSnapshot(text))
            "event" -> event(text, head)
            else -> ThreadStreamItem.Unknown(head.kind)
        }
    }

    /** The official client's way: expand the ids of the whole tree, then decode it without a table. */
    private fun expandedSnapshot(text: String): ThreadSnapshot {
        val tree = IdTable.expand(Json.parseToJsonElement(text).jsonObject, "projection")
        return ProtocolJson.turnItems.decodeFromJsonElement(ThreadSnapshot.serializer(), tree)
    }

    private fun dropUnknown(snapshot: ThreadSnapshot) {
        val p = snapshot.projection
        if (p.turnItems.any { it is UnknownItem }) p.turnItems = p.turnItems.filterNot { it is UnknownItem }
        if (p.visibleTurnItems.any { it.item is UnknownItem }) p.visibleTurnItems = p.visibleTurnItems.filterNot { it.item is UnknownItem }
    }

    private fun event(text: String, head: Head): ThreadStreamItem.Event {
        var type = ""
        var start = -1
        var end = -1
        JsonScan.forEachField(text, head.eventStart) { ks, ke, vs, ve ->
            if (JsonScan.regionEquals(text, ks, ke, "type")) type = JsonScan.plainString(text, vs, ve).orEmpty()
            if (JsonScan.regionEquals(text, ks, ke, "payload")) { start = vs; end = ve }
            true
        }
        val payload = if (start < 0) EventPayload.Other else payload(type, text, start, end)
        return ThreadStreamItem.Event(head.sequence, type, payload)
    }

    private fun payload(type: String, text: String, start: Int, end: Int): EventPayload {
        fun <T> of(serializer: DeserializationStrategy<T>): T = ProtocolJson.plain.decodeFromString(serializer, text.substring(start, end))
        return when (type) {
            "turn-item.updated" -> turnItem(text, start, end).let { if (it is UnknownItem) EventPayload.Other else EventPayload.OfItem(it) }
            "message.updated" -> EventPayload.OfMessage(of(Message.serializer()))
            "run.created", "run.updated" -> EventPayload.OfRun(of(Run.serializer()))
            "runtime-request.updated" -> EventPayload.OfRequest(of(RuntimeRequest.serializer()))
            "plan.updated" -> EventPayload.OfPlan(of(Plan.serializer()))
            "subagent.updated" -> EventPayload.OfSubagent(of(Subagent.serializer()))
            "checkpoint.captured" -> EventPayload.OfCheckpoint(of(Checkpoint.serializer()))
            in THREAD_EVENTS -> EventPayload.OfThread(of(AppThread.serializer()))
            else -> EventPayload.Other
        }
    }

    /** `kind`, `sequence` and where `event` starts, read in wire order without scanning the event itself. */
    private class Head(val kind: String, val sequence: Long, val eventStart: Int) {
        companion object {
            fun of(text: String): Head {
                var kind = ""
                var sequence = -1L
                var event = -1
                JsonScan.forEachFieldStart(text) { ks, ke, vs ->
                    when {
                        JsonScan.regionEquals(text, ks, ke, "kind") -> kind = JsonScan.plainString(text, vs, JsonScan.endOfValue(text, vs)).orEmpty()
                        JsonScan.regionEquals(text, ks, ke, "sequence") -> sequence = text.substring(vs, JsonScan.endOfValue(text, vs)).toLong()
                        JsonScan.regionEquals(text, ks, ke, "event") -> event = vs
                    }
                    // `kind` comes first on the wire; a snapshot needs nothing else from here.
                    kind == "" || (kind == "event" && (sequence < 0 || event < 0))
                }
                return Head(kind, sequence, event)
            }
        }
    }

    companion object {
        /** Events whose payload is the whole thread record (`orchestrationV2.ts`, OrchestrationV2DomainEvent). */
        val THREAD_EVENTS = setOf(
            "thread.created", "thread.archived", "thread.unarchived", "thread.deleted", "thread.settled", "thread.unsettled",
            "thread.snoozed", "thread.unsnoozed", "thread.pinned", "thread.auto-settle-set", "thread.unpinned", "thread.pin-reordered",
            "thread.active-reordered", "thread.tags-updated", "thread.tool-overrides-updated", "thread.visited", "thread.marked-unread",
            "thread.metadata-updated", "thread.pull-request-synced", "thread.issue-synced", "thread.runtime-mode-updated",
            "thread.interaction-mode-updated", "thread.model-selection-updated", "thread.provider-switched", "thread.guest-share-updated",
        )
    }
}

/** The kotlinx way: generated sealed serializers. Builds a tree for every item, because `type` is not the first key. */
object SealedUnionDecoder : ThreadDecoder() {
    override fun snapshot(text: String): ThreadSnapshot = ProtocolJson.turnItems.decodeFromString(ThreadSnapshot.serializer(), text)

    override fun turnItem(text: String, start: Int, end: Int): TurnItem =
        ProtocolJson.turnItems.decodeFromString(TurnItem.serializer(), text.substring(start, end))
}
