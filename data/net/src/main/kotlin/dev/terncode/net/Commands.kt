// The commands as T3's mobile client builds them (packages/contracts/src/orchestrationV2.ts at 58a4e59, MIT, see NOTICE).
package dev.terncode.net

import dev.terncode.sync.outbox.CommandTooLong
import dev.terncode.sync.outbox.Effect
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxLimits
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A model of one of the machine's providers. */
class ModelChoice(val instanceId: String, val model: String)

/**
 * What the user can ask for, as the outbox takes it. Every payload carries the ids the outbox gives: core/sync/THREATS.md
 * rests on it. A command is built once.
 */
object Commands {
    /** Throws [CommandTooLong] for a text that T3 would not take. */
    fun message(threadId: String, text: String, model: ModelChoice): NewCommand {
        if (text.length > OutboxLimits.TEXT) throw CommandTooLong(text.length, OutboxLimits.TEXT)
        return NewCommand(threadId, Effect.Message) { commandId, messageId ->
            command("message.dispatch", commandId, threadId) {
                created()
                put("messageId", checkNotNull(messageId))
                put("text", text)
                put("attachments", JsonArray(emptyList()))
                put("modelSelection", selection(model))
                putJsonObject("dispatchMode") { put("type", "start_immediately") }
            }
        }
    }

    /** [decision]: `accept`, `decline` and whatever else the request offers. */
    fun approval(threadId: String, requestId: String, decision: String): NewCommand = respond(threadId, requestId) { put("decision", decision) }

    fun answers(threadId: String, requestId: String, answers: Map<String, String>): NewCommand = respond(threadId, requestId) {
        putJsonObject("answers") { answers.forEach { (question, answer) -> put(question, answer) } }
    }

    private fun respond(threadId: String, requestId: String, body: JsonObjectBuilder.() -> Unit) = NewCommand(threadId, Effect.Request(requestId)) { commandId, _ ->
        command("runtime-request.respond", commandId, threadId) {
            put("requestId", requestId)
            body()
        }
    }

    fun interrupt(threadId: String, runId: String): NewCommand = NewCommand(threadId, Effect.Receipt) { commandId, _ ->
        command("run.interrupt", commandId, threadId) { put("runId", runId) }
    }

    fun createThread(threadId: String, projectId: String, title: String, model: ModelChoice): NewCommand = NewCommand(threadId, Effect.Create) { commandId, _ ->
        command("thread.create", commandId, threadId) {
            created()
            put("projectId", projectId)
            put("title", title)
            put("modelSelection", selection(model))
            put("runtimeMode", "approval-required")
            put("interactionMode", "default")
            put("branch", JsonNull)
            put("worktreePath", JsonNull)
        }
    }

    private fun selection(model: ModelChoice): JsonObject = buildJsonObject {
        put("instanceId", model.instanceId)
        put("model", model.model)
    }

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
