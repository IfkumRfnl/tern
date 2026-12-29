// What becomes of an edit whose message has left the queue follows T3 Code apps/mobile/src/state/queued-run-edit.ts
// (exitQueuedRunEdit, resolveQueuedEditPayload) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.text
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import java.util.UUID
import kotlinx.serialization.json.Json

/** The files added to a queued message while it is edited: a field of the attachment desk of its own, until the edit is saved or given up. */
internal object QueuedEdit {
    fun prefix(thread: ThreadKey) = "${Drafts.key(thread.environmentId, thread.threadId)}#edit/"

    fun key(thread: ThreadKey, messageId: String) = prefix(thread) + messageId

    /** What an edit takes along: [files] are held under [holder] until the outbox has the order. */
    class Taken(val holder: String, val files: List<Attachment>)

    /** At once: the field is emptied as soon as the edit ends. */
    fun take(backend: Backend, thread: ThreadKey, messageId: String): Taken {
        val field = key(thread, messageId)
        val holder = "edit-${UUID.randomUUID()}"
        return Taken(holder, backend.attachments.take(field, holder, backend.attachments[field], thread.environmentId))
    }

    /** The edit cannot be saved: its words and new files go to the thread's own draft. Not on the main thread. */
    fun back(backend: Backend, thread: ThreadKey, words: String, taken: Taken? = null, id: String = "edit-${UUID.randomUUID()}") {
        val draftKey = Drafts.key(thread.environmentId, thread.threadId)
        if (taken != null && taken.files.isNotEmpty()) backend.attachments.give(taken.holder, draftKey, thread.environmentId, taken.files)
        if (backend.words.put(KeptWord(id, thread, draftKey, Draft(words), WordsFrom.Unsent))) backend.words.ready(id)
    }

    /** The machine refused an edit that had left the phone: the message had started meanwhile. */
    fun refused(backend: Backend, machine: Machine, threadId: String, item: OutboxItem) {
        if (SentCommands.head(item)?.type != "queued-run.edit" || item.status != OutboxStatus.Rejected && item.status != OutboxStatus.NotSent) return
        val words = runCatching { Json.parseToJsonElement(item.command.payload).text("text") }.getOrNull()
        if (!words.isNullOrBlank()) back(backend, ThreadKey(machine.id, threadId), words, id = item.command.commandId)
    }
}
