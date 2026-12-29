// Follows T3 Code apps/mobile/src/features/threads/ThreadRouteScreen.tsx (`handleWorkLocally`) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.maybe
import dev.terncode.calls.trouble
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.Selections
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.thread.ThreadState
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The thread whose worktree is still being made is begun again in the project's own folder: its setup is cancelled, and
 * only when the machine says that it was does the first message go out again, as a new thread's.
 */
internal class WorkLocally(private val calls: MachineCalls, private val key: ThreadKey, private val launch: (ThreadKey, JsonObject, OutgoingMessage) -> Unit) {
    /** Null when it is on its way, else what the user is told. [there] hears of the new thread. */
    suspend fun start(state: ThreadState, there: (ThreadKey) -> Unit): String? {
        val to = ThreadKey(key.environmentId, LaunchIds.newThreadId())
        // Read before anything is cancelled: what cannot be sent again is not given up.
        val (payload, message) = payload(state, to) ?: return "The message is not here yet. Try again"
        val answer = calls.ask("worktreeSetup.cancel", buildJsonObject { put("threadId", key.threadId) })
        answer.trouble(calls.name)?.let { return it }
        if ((answer as Answer.Given).value.maybe("cancelled") != true) return "The worktree is already set up"
        launch(to, payload, message)
        there(to)
        return null
    }

    companion object {
        fun canStart(state: ThreadState): Boolean = messageOf(state) != null

        /** The message of a thread that has only this one: one with a past, such as a fork, would lose it. */
        private fun messageOf(state: ThreadState): UserMessageItem? {
            val data = state.data ?: return null
            if (data.records.runs.size != 1) return null
            return data.items.mapNotNull { it as? UserMessageItem }.singleOrNull()?.takeIf { it.threadId == data.thread.id && !it.textOmitted }
        }

        private fun payload(state: ThreadState, to: ThreadKey): Pair<JsonObject, OutgoingMessage>? {
            val said = messageOf(state) ?: return null
            val thread = state.data?.thread ?: return null
            val run = RunSettings(Selections.of(thread.modelSelection) ?: return null, Selections.access(thread.runtimeMode.wire) ?: return null)
            // The machine has the files already.
            val files = said.attachments.map { a ->
                Attachment(a.id, if (a.type == "image") AttachmentKind.Image else AttachmentKind.File, a.name.orEmpty(), mime = a.mimeType.orEmpty(), size = a.sizeBytes ?: 0, remoteId = a.id)
            }
            val message = OutgoingMessage("message-${UUID.randomUUID()}", Draft(said.text), files, interactionMode = thread.interactionMode)
            val context = said.context?.let { runCatching { it.parse() as? JsonObject }.getOrNull() }
            val payload = Payloads.launch("command-${UUID.randomUUID()}", to.threadId, thread.projectId, thread.title, run, thread.interactionMode, Payloads.Workspace.Root(null), message, context)
            return payload to message
        }
    }
}
