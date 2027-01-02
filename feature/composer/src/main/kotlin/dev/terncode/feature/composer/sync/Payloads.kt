// The commands as T3's mobile client builds them (packages/contracts/src/orchestrationV2.ts OrchestrationV2Command and
// packages/client-runtime/src/operations/commands.ts startThreadTurn at 58a4e59, MIT, see NOTICE).
package dev.terncode.feature.composer.sync

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OptionSelection
import dev.terncode.feature.composer.model.OptionValue
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.QuestionAnswer
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Model selections and access between the wire and the screens. */
object Selections {
    fun access(wire: String?): Access? = Access.entries.firstOrNull { it.wire == wire }

    /** Of a thread; null when it names no model. */
    fun of(s: dev.terncode.protocol.model.ModelSelection): ModelSelection? =
        if (s.model.isEmpty()) null else ModelSelection(s.instanceId, s.model, options(s.options?.let { runCatching { it.parse() }.getOrNull() }))

    fun of(json: JsonElement?): ModelSelection? {
        val model = json.text("model") ?: return null
        return ModelSelection(json.text("instanceId") ?: return null, model, options(json.member("options")))
    }

    /** A list of ids and values, or the map that older servers send. */
    fun options(json: JsonElement?): List<OptionSelection> = when (json) {
        is JsonArray -> json.mapNotNull { o -> o.text("id")?.let { id -> value(o.member("value"))?.let { OptionSelection(id, it) } } }
        is JsonObject -> json.mapNotNull { (id, v) -> value(v)?.let { OptionSelection(id, it) } }
        else -> emptyList()
    }

    private fun value(v: JsonElement?): OptionValue? {
        val p = v as? JsonPrimitive ?: return null
        if (p.isString) return OptionValue.Text(p.content)
        return p.content.toBooleanStrictOrNull()?.let { OptionValue.Flag(it) }
    }

    fun json(s: ModelSelection): JsonObject = buildJsonObject {
        put("instanceId", s.instanceId)
        put("model", s.model)
        if (s.options.isEmpty()) return@buildJsonObject
        put("options", buildJsonArray {
            for (o in s.options) add(buildJsonObject {
                put("id", o.id)
                when (val v = o.value) {
                    is OptionValue.Text -> put("value", v.value)
                    is OptionValue.Flag -> put("value", v.value)
                }
            })
        })
    }
}

/** A message as it goes out, apart from its ids. */
/** [idleCompaction]: T3's word for a `/compact` sent because the thread was quiet, `onReturn` from a client. */
/** [context]: T3's `OrchestrationMessageContext` (version 1, records), as it goes. */
class OutgoingText(val text: String, val model: ModelSelection?, val mode: SendMode, val freshContext: Boolean = false, val titleSeed: String? = null, val attachments: List<Attachment> = emptyList(), val idleCompaction: String? = null, val context: JsonObject? = null)

/**
 * What the user can ask of a thread, as the outbox takes it. A payload is built once, from the ids the outbox gives:
 * core/sync/THREATS.md rests on it.
 */
object Payloads {
    fun message(threadId: String, m: OutgoingText): NewCommand = NewCommand(threadId, Effect.Message) { commandId, messageId ->
        command("message.dispatch", commandId, threadId) {
            created()
            put("messageId", checkNotNull(messageId))
            put("text", m.text)
            put("attachments", buildJsonArray { for (a in m.attachments) add(attachment(a)) })
            m.titleSeed?.let { put("titleSeed", it) }
            // T3 chooses no model for a thread whose model nobody knows here.
            if (m.model != null && m.model.instanceId.isNotEmpty()) put("modelSelection", Selections.json(m.model))
            if (m.freshContext) put("freshContext", true)
            m.idleCompaction?.let { put("idleCompaction", it) }
            m.context?.let { put("context", it) }
            // A fresh session never steers. The server decides whether it can, and starts or queues the message if not.
            if (!m.freshContext) when (m.mode) {
                SendMode.Start -> put("deliveryIntent", "auto")
                SendMode.Steer -> put("deliveryIntent", "steer")
                SendMode.Restart -> put("deliveryIntent", "restart")
                SendMode.Queue -> Unit
            }
            putJsonObject("dispatchMode") { put("type", if (m.mode == SendMode.Queue) "queue_after_active" else "start_immediately") }
        }
    }

    /** Stands for a file that is still on its way: the machine's own name for it takes its place before the message goes out. */
    const val ON_ITS_WAY = "local-"

    /** As the machine was told of it when it was uploaded. */
    fun attachment(a: Attachment): JsonObject = buildJsonObject {
        put("type", if (a.kind == AttachmentKind.Image) "image" else "file")
        put("id", a.remoteId ?: (ON_ITS_WAY + a.id))
        put("name", a.name)
        put("mimeType", a.mime)
        put("sizeBytes", a.size)
    }

    /** In the project's own checkout: a new worktree needs a request the outbox does not know (`launchThread`). */
    fun createThread(threadId: String, projectId: String, title: String, model: ModelSelection, access: Access, interactionMode: String, captain: Boolean = false): NewCommand =
        NewCommand(threadId, Effect.Create) { commandId, _ ->
            command("thread.create", commandId, threadId) {
                created()
                put("projectId", projectId)
                put("title", title)
                put("modelSelection", Selections.json(model))
                put("runtimeMode", access.wire)
                put("interactionMode", interactionMode)
                put("branch", JsonNull)
                put("worktreePath", JsonNull)
                if (captain) put("captain", true)
            }
        }

    /**
     * A thread with its first message and a place to work in, as T3's clients start one that needs more than the folder as it is
     * (`orchestration.launchThread`). Sent again with the same ids it is the same thread.
     */
    fun launch(commandId: String, threadId: String, projectId: String, title: String, run: RunSettings, interactionMode: String, workspace: Workspace, message: OutgoingMessage, context: JsonObject? = null, captain: Boolean = false): JsonObject = buildJsonObject {
        put("commandId", commandId)
        if (captain) put("captain", true)
        put("creationSource", "mobile")
        put("threadId", threadId)
        put("projectId", projectId)
        put("title", title)
        put("generateTitle", true)
        put("modelSelection", Selections.json(run.model))
        put("runtimeMode", run.access.wire)
        put("interactionMode", interactionMode)
        put("workspaceStrategy", strategy(workspace))
        putJsonObject("initialMessage") {
            put("messageId", message.id)
            put("text", message.text)
            put("attachments", buildJsonArray { message.attachments.forEach { add(attachment(it)) } })
            context?.let { put("context", it) }
        }
    }

    /** The same launch in another place: a pull request's worktree is known only when it is made, at send time. */
    fun withWorkspace(launch: JsonObject, workspace: Workspace): JsonObject = JsonObject(launch + ("workspaceStrategy" to strategy(workspace)))

    private fun strategy(workspace: Workspace): JsonObject = buildJsonObject {
        when (workspace) {
            is Workspace.Root -> {
                put("type", "root")
                workspace.branch?.let { put("branch", it) }
            }
            is Workspace.Existing -> {
                put("type", "existing_worktree")
                put("worktreePath", workspace.path)
                workspace.branch?.let { put("branch", it) }
            }
            is Workspace.New -> {
                put("type", "worktree")
                put("baseRef", workspace.base)
                if (workspace.fromOrigin) put("startFromOrigin", true)
                // Only a choice the user made: without one the server takes its own default (T3 strategyRepositories).
                workspace.repositories?.let { paths -> put("repositories", buildJsonArray { paths.forEach { p -> add(buildJsonObject { put("path", p) }) } }) }
            }
        }
    }

    /** Where a new thread works. */
    sealed interface Workspace {
        data class Root(val branch: String?) : Workspace
        data class Existing(val path: String, val branch: String?) : Workspace
        data class New(val base: String, val fromOrigin: Boolean, val repositories: List<String>? = null) : Workspace
    }

    /** The same answer, whatever screen it is given on. */
    fun answer(threadId: String, requestId: String, answer: RequestAnswer): NewCommand = NewCommand(threadId, Effect.Request(requestId)) { commandId, _ ->
        if (answer is RequestAnswer.Dismissed) command("thread.user-input.dismiss", commandId, threadId) { put("requestId", requestId) }
        else command("runtime-request.respond", commandId, threadId) {
            put("requestId", requestId)
            when (answer) {
                is RequestAnswer.Decided -> {
                    put("decision", answer.decision.wire)
                    answer.feedback?.takeIf { it.isNotBlank() }?.let { put("feedback", it) }
                }
                is RequestAnswer.Answers -> {
                    putJsonObject("answers") { answer.byQuestion.forEach { (id, a) -> put(id, given(a)) } }
                    answer.model?.let { put("modelSelection", Selections.json(it)) }
                    val files = answer.files.filterValues { it.isNotEmpty() }
                    if (files.isNotEmpty()) putJsonObject("attachmentsByQuestionId") { files.forEach { (id, all) -> put(id, buildJsonArray { all.forEach { add(attachment(it)) } }) } }
                }
                RequestAnswer.Dismissed -> Unit
            }
        }
    }

    private fun given(a: QuestionAnswer): JsonElement = when (a) {
        is QuestionAnswer.One -> JsonPrimitive(a.text)
        is QuestionAnswer.Many -> buildJsonArray { a.texts.forEach { add(JsonPrimitive(it)) } }
    }

    fun access(threadId: String, access: Access) = simple("thread.runtime-mode.set", threadId, isUrgent = false) { put("runtimeMode", access.wire) }

    fun interrupt(threadId: String, runId: String) = simple("run.interrupt", threadId, isUrgent = true) {
        put("runId", runId)
        put("holdQueue", true)
    }

    fun cancelQueued(threadId: String, runId: String) = simple("queued-run.cancel", threadId, isUrgent = true) { put("runId", runId) }

    fun settle(threadId: String) = simple("thread.settle", threadId)

    fun unsettle(threadId: String) = simple("thread.unsettle", threadId) { put("reason", "user") }

    fun snooze(threadId: String, untilIso: String) = simple("thread.snooze", threadId) { put("snoozedUntil", untilIso) }

    fun unsnooze(threadId: String) = simple("thread.unsnooze", threadId) { put("reason", "user") }

    fun pin(threadId: String, on: Boolean) = simple(if (on) "thread.pin" else "thread.unpin", threadId)

    fun archive(threadId: String, on: Boolean) = simple(if (on) "thread.archive" else "thread.unarchive", threadId)

    fun delete(threadId: String) = simple("thread.delete", threadId)

    fun rename(threadId: String, title: String) = simple("thread.metadata.update", threadId) { put("title", title) }

    fun regenerateTitle(threadId: String) = simple("thread.metadata.update", threadId) { put("regenerateTitle", true) }

    /** [threadId] is the new one's. [runId]: up to the end of that run; null: up to the last one that is done. */
    fun fork(threadId: String, sourceThreadId: String, runId: String?, title: String, sideChat: Boolean = false): NewCommand = NewCommand(threadId, Effect.Create) { commandId, _ ->
        buildJsonObject {
            put("type", "thread.fork")
            put("commandId", commandId)
            created()
            put("sourceThreadId", sourceThreadId)
            put("targetThreadId", threadId)
            putJsonObject("sourcePoint") {
                put("type", if (runId == null) "latest_stable" else "run")
                runId?.let { put("runId", it) }
            }
            put("title", title)
            if (sideChat) put("sideChat", true)
        }.toString()
    }

    /** A fork's last turn goes back into the thread it came from (T3: commands.ts mergeThreadBack). */
    fun mergeBack(sourceThreadId: String, targetThreadId: String, runId: String): NewCommand = simple("thread.merge_back", sourceThreadId) {
        created()
        put("sourceThreadId", sourceThreadId)
        put("targetThreadId", targetThreadId)
        putJsonObject("sourcePoint") {
            put("type", "run")
            put("runId", runId)
        }
    }

    /** New words for a queued run's message. [attachments] replace all of its files; null leaves them as they are. */
    fun reviseQueued(threadId: String, runId: String, text: String, attachments: List<JsonObject>? = null): NewCommand = simple("queued-run.edit", threadId) {
        put("runId", runId)
        put("text", text)
        if (attachments != null) put("attachments", JsonArray(attachments))
    }

    fun markUnread(threadId: String) = simple("thread.mark-unread", threadId)

    /** Seen. Worth nothing later, so it is not kept for long. */
    fun visit(threadId: String, atIso: String, opened: Boolean) = simple("thread.visit", threadId, isUrgent = true) {
        put("visitedAt", atIso)
        if (opened) put("opened", true)
    }

    private fun simple(type: String, threadId: String, isUrgent: Boolean = false, body: JsonObjectBuilder.() -> Unit = {}): NewCommand =
        NewCommand(threadId, Effect.Receipt, isUrgent) { commandId, _ -> command(type, commandId, threadId, body) }

    private fun JsonObjectBuilder.created() {
        put("createdBy", "user")
        put("creationSource", "mobile")
    }

    private fun command(type: String, commandId: String, threadId: String, body: JsonObjectBuilder.() -> Unit): String = buildJsonObject {
        put("type", type)
        put("commandId", commandId)
        put("threadId", threadId)
        body()
    }.toString()
}
