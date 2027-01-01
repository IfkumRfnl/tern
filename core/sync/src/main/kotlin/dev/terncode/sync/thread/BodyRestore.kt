// Ported from T3 Code packages/shared/src/orchestrationV2DedupedBodies.ts at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.CheckpointFile
import dev.terncode.protocol.model.CheckpointItem
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.ThreadProjection
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.protocol.model.Visibility

/**
 * The server blanks the body of an item whose record already carries it and marks the field; here it is copied back. The
 * items are fresh from the decoder and nobody else has them, so they are completed in place. A marked body whose record
 * is missing or blank stays blank and marked; one that is completed from a shortened record stays marked.
 */
internal object BodyRestore {
    interface Source {
        fun message(id: String): Message?
        fun checkpoint(id: String): Checkpoint?
        fun subagent(id: String): Subagent?
    }

    fun item(item: TurnItem, source: Source) {
        when (item) {
            is UserMessageItem -> if (item.textOmitted) source.message(item.messageId)?.let {
                item.text = it.text
                item.textOmitted = false
            }
            is AssistantMessageItem -> if (item.textOmitted) source.message(item.messageId)?.let {
                item.text = it.text
                item.textOmitted = false
            }
            is CheckpointItem -> if (item.filesOmitted) source.checkpoint(item.checkpointId)?.let { checkpoint(item, it.files) }
            is SubagentItem -> if (item.promptOmitted || item.resultOmitted) source.subagent(item.subagentId)?.let { subagentItem(item, it) }
            else -> Unit
        }
    }

    private fun subagentItem(item: SubagentItem, from: Subagent) {
        if (item.promptOmitted && item.prompt.isEmpty() && from.prompt.isNotEmpty()) {
            item.prompt = from.prompt
            item.promptOmitted = from.promptOmitted
        }
        if (item.resultOmitted && item.result == null && from.result != null) {
            item.result = from.result
            item.resultOmitted = from.resultOmitted
        }
    }

    /** The record may hold fewer files than there were: then the item says how many are missing. */
    private fun checkpoint(item: CheckpointItem, files: List<CheckpointFile>) {
        val total = item.filesTotal?.count
        if (files.isEmpty() && total != null && total > 0) return
        item.files = files
        if (total != null && files.size < total) return
        item.filesOmitted = false
        item.filesTotal = null
    }

    /** For a repeated `subagent.updated`, whose [previous] was sent earlier on this stream. */
    fun subagent(value: Subagent, previous: Subagent?) {
        if (previous == null) return
        if (value.promptOmitted && value.prompt.isEmpty() && previous.prompt.isNotEmpty()) {
            value.prompt = previous.prompt
            value.promptOmitted = previous.promptOmitted
        }
        if (value.resultOmitted && value.result == null && previous.result != null) {
            value.result = previous.result
            value.resultOmitted = previous.resultOmitted
        }
    }

    /** Call on every decoded snapshot. Inherited rows belong to another thread, whose records are not here. */
    fun snapshot(projection: ThreadProjection) {
        val source = SnapshotSource(projection)
        for (row in projection.visibleTurnItems) {
            if (row.visibility == Visibility.Local || row.sourceThreadId == projection.thread.id) item(row.item, source)
        }
        for (item in projection.turnItems) item(item, source)
    }

    /** Builds each index at its first lookup, so a snapshot without marked items builds none. */
    private class SnapshotSource(private val projection: ThreadProjection) : Source {
        private val messages by lazy(LazyThreadSafetyMode.NONE) { projection.messages.associateBy { it.id } }
        private val checkpoints by lazy(LazyThreadSafetyMode.NONE) { projection.checkpoints.associateBy { it.id } }
        private val subagents by lazy(LazyThreadSafetyMode.NONE) { projection.subagents.associateBy { it.id } }

        override fun message(id: String) = messages[id]
        override fun checkpoint(id: String) = checkpoints[id]
        override fun subagent(id: String) = subagents[id]
    }
}
