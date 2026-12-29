// After T3 packages/client-runtime/src/state/threadUndo.ts (`executeThreadUndo`) at 2fe9f9329. MIT, see NOTICE.
package dev.terncode.live

import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UndoStep
import dev.terncode.feature.inbox.sync.RowEdit
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** The commands of an undo, in order, each with what the row shows until the machine answers. */
internal object InboxRestore {
    class Step(val edit: RowEdit?, val command: NewCommand, val type: String, val body: (String) -> String)

    /** A snooze that has run out by [now] is left out: the machine refuses an expired one. */
    fun steps(threadId: String, plan: List<UndoStep>, now: Long): List<Step> = plan.mapNotNull { step ->
        when (step) {
            is UndoStep.Unsettle -> make(threadId, RowEdit.Recent, "thread.unsettle") {
                put("reason", "user")
                // Undo of a settle puts the Active anchor back instead of moving the thread to the top.
                if (step.known) put("restoreUnsettledAt", step.restoreUnsettledAt?.let(::JsonPrimitive) ?: JsonNull)
            }
            UndoStep.Unsnooze -> make(threadId, RowEdit.Recent, "thread.unsnooze") { put("reason", "user") }
            is UndoStep.Pin -> make(threadId, RowEdit.Pinned(true), "thread.pin") { step.orderKey?.let { put("orderKey", it) } }
            is UndoStep.ReorderActive -> make(threadId, null, "thread.active.reorder") { put("orderKey", step.orderKey) }
            is UndoStep.Snooze -> if (expired(step.until, now)) null else make(threadId, null, "thread.snooze") { put("snoozedUntil", step.until) }
        }
    }

    private fun expired(iso: String, now: Long) = runCatching { Instant.parse(iso).toEpochMilli() <= now }.getOrDefault(true)

    private fun make(threadId: String, edit: RowEdit?, type: String, body: JsonObjectBuilder.() -> Unit): Step {
        val json = { commandId: String ->
            buildJsonObject {
                put("type", type)
                put("commandId", commandId)
                put("threadId", threadId)
                body()
            }.toString()
        }
        return Step(edit, NewCommand(threadId, Effect.Receipt, isUrgent = false) { commandId, _ -> json(commandId) }, type, json)
    }
}

/** [send]: the first step, which the row shows at once and takes back if the machine says no; [quiet]: the rest, in order. */
internal fun restore(a: InboxAction.Restore, now: Long, send: (ThreadKey, RowEdit?, NewCommand) -> Unit, quiet: (ThreadKey, NewCommand) -> Unit) {
    InboxRestore.steps(a.key.threadId, a.steps, now).forEachIndexed { i, step ->
        if (i == 0 && step.edit != null) send(a.key, step.edit, step.command) else quiet(a.key, step.command)
    }
}
