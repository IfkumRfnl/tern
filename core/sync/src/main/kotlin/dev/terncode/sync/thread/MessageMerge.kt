// Ported from T3 Code packages/client-runtime/src/state/threadHistoryMerge.ts (mergeOlderMessagesIntoProjection,
// mergeRestoredHistoryMessagesIntoProjection) at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.Entity
import dev.terncode.protocol.model.HistoryPage
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Role
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.sync.list.Chunked
import java.time.Instant

/**
 * The messages of older rows: those that came with the page, then those its items stand for. A message already held is
 * newer and stays. Each goes where its item is in the thread.
 */
internal object MessageMerge {
    fun merge(data: ThreadData, page: HistoryPage): ThreadData = restored(sent(data, page.messages), page.items)

    private class Placed(val message: Message, val ordinal: Long)

    private val inOrder = compareBy<Placed> { it.ordinal }.thenBy { millis(it.message.createdAt) }.thenBy { it.message.id }

    private fun sent(data: ThreadData, older: List<Message>): ThreadData {
        if (older.isEmpty()) return data
        val runs = Runs(data)
        val known = data.records.messages.mapTo(HashSet()) { it.id }
        val added = older.filter { it.runId !in runs.rolledBack && known.add(it.id) }
        if (added.isEmpty()) return data
        val ordinals = Ordinals()
        for (row in data.rows) ordinals.add(row.item)
        for (item in data.items) if (item.runId !in runs.rolledBack) ordinals.add(item)
        val (placed, loose) = added.partition { ordinals[it] != null }
        val merged = merged(data.records.messages, placed.map { Placed(it, checkNotNull(ordinals[it])) }) { new, held ->
            val at = ordinals[held]
            when {
                at != null -> isBefore(new, held, at)
                held.workflowScript != new.message.workflowScript -> new.message.workflowScript
                runs.isUnstarted(held) -> true
                else -> runs.compare(new.message, held)?.let { it < 0 } ?: (millis(new.message.createdAt) <= millis(held.createdAt))
            }
        }
        return with(data, loose + merged)
    }

    private fun restored(data: ThreadData, older: List<TimelineRow>): ThreadData {
        if (older.isEmpty()) return data
        val runs = Runs(data)
        fun isOwn(row: TimelineRow) = row.visibility == Visibility.Local || row.sourceThreadId == data.thread.id
        val known = data.records.messages.mapTo(HashSet()) { it.id }
        val added = older.mapNotNull { row ->
            if (!isOwn(row) || row.item.runId in runs.rolledBack) return@mapNotNull null
            Message.of(row.item)?.takeIf { known.add(it.id) }?.let { Placed(it, row.item.ordinal) }
        }
        if (added.isEmpty()) return data
        val ordinals = Ordinals()
        for (row in data.rows) if (isOwn(row) && row.item.runId !in runs.rolledBack) ordinals.add(row.item)
        for (item in data.items) if (item.runId !in runs.rolledBack) ordinals.add(item)
        for (row in older) if (isOwn(row) && row.item.runId !in runs.rolledBack) ordinals.add(row.item)
        return with(data, merged(data.records.messages, added) { new, held ->
            val at = ordinals[held]
            if (at != null) isBefore(new, held, at) else isBeforeLoose(new.message, held, runs)
        })
    }

    private fun isBefore(new: Placed, held: Message, at: Long): Boolean {
        if (new.ordinal != at) return new.ordinal < at
        val apart = millis(new.message.createdAt).compareTo(millis(held.createdAt))
        return if (apart != 0) apart < 0 else new.message.id < held.id
    }

    /** [held] has no item that says where it is. */
    private fun isBeforeLoose(new: Message, held: Message, runs: Runs): Boolean {
        if (runs.isUnstarted(held) && !runs.isUnstarted(new)) return true
        runs.compare(new, held)?.let { return it < 0 }
        val apart = millis(new.createdAt).compareTo(millis(held.createdAt))
        return when {
            apart != 0 -> apart < 0
            held.workflowScript -> false
            held.runId != null && held.runId == new.runId -> !(held.role == Role.User && new.role == Role.Assistant)
            else -> true
        }
    }

    private inline fun merged(before: List<Message>, added: List<Placed>, isBefore: (Placed, Message) -> Boolean): List<Message> {
        val sorted = added.sortedWith(inOrder)
        val out = ArrayList<Message>(before.size + sorted.size)
        var next = 0
        for (held in before) {
            while (next < sorted.size && isBefore(sorted[next], held)) out += sorted[next++].message
            out += held
        }
        while (next < sorted.size) out += sorted[next++].message
        return out
    }

    private fun with(data: ThreadData, messages: List<Message>) =
        data.with(records = data.records.with(RecordKind.Message, Chunked.of<Entity>(messages)))

    /** The first place of each message in the thread. */
    private class Ordinals {
        private val byMessage = HashMap<String, Long>()

        fun add(item: TurnItem) {
            val id = (item as? UserMessageItem)?.messageId ?: (item as? AssistantMessageItem)?.messageId ?: return
            byMessage[id] = minOf(item.ordinal, byMessage[id] ?: Long.MAX_VALUE)
        }

        operator fun get(message: Message): Long? = byMessage[message.id]
    }

    private class Runs(data: ThreadData) {
        private val ordinals = HashMap<String?, Long>()
        private val unstarted = HashSet<String?>()
        private val waiting = HashSet<String?>()
        val rolledBack = HashSet<String?>()

        init {
            for (run in data.records.runs) {
                ordinals[run.id] = run.ordinal
                if (run.status == RunStatus.RolledBack) rolledBack += run.id
                if (run.status == RunStatus.Queued || (run.startedAt == null && run.status != RunStatus.RolledBack)) {
                    unstarted += run.id
                    waiting += run.userMessageId
                }
            }
        }

        fun isUnstarted(message: Message) = message.id in waiting || message.runId in unstarted

        /** By their runs; null where these say nothing. */
        fun compare(new: Message, held: Message): Int? {
            val a = ordinals[new.runId] ?: return null
            val b = ordinals[held.runId] ?: return null
            return a.compareTo(b).takeIf { it != 0 }
        }
    }

    private fun millis(at: String): Long = runCatching { Instant.parse(at).toEpochMilli() }.getOrDefault(0)
}
