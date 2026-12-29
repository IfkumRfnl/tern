package dev.terncode.feature.thread.fake

import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.Visibility
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Rows and records of threads that nobody had. */
internal object Make {
    private fun json(value: Any?): JsonElement = when (value) {
        null -> JsonNull
        is JsonElement -> value
        is Number -> JsonPrimitive(value)
        is Boolean -> JsonPrimitive(value)
        is List<*> -> kotlinx.serialization.json.JsonArray(value.map { json(it) })
        is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to json(v) })
        else -> JsonPrimitive(value.toString())
    }

    fun item(type: String, id: String, vararg fields: Pair<String, Any?>): TurnItem {
        val base = mapOf(
            "type" to type, "id" to id, "threadId" to "thread", "runId" to "run-1", "status" to "completed",
            "startedAt" to "2026-06-20T10:00:00.000Z", "completedAt" to "2026-06-20T10:00:02.000Z", "updatedAt" to "2026-06-20T10:00:02.000Z",
        )
        return ProtocolJson.turnItems.decodeFromJsonElement(TurnItem.serializer(), json(base + fields))
    }

    fun row(item: TurnItem) = TimelineRow(0, Visibility.Local, "thread", item.id, item)

    fun user(id: String, text: String, vararg more: Pair<String, Any?>) =
        row(item("user_message", id, "messageId" to "msg-$id", "text" to text, "inputIntent" to "turn_start", *more))

    fun agent(id: String, text: String, streaming: Boolean = false) = row(
        item("assistant_message", id, "messageId" to "msg-$id", "text" to text, "streaming" to streaming, "status" to if (streaming) "running" else "completed"),
    )

    fun command(id: String, input: String, vararg more: Pair<String, Any?>) = row(item("command_execution", id, "input" to input, *more))

    fun edit(id: String, file: String, diff: String? = null, vararg more: Pair<String, Any?>) =
        row(item("file_change", id, "fileName" to file, "diffStr" to diff, *more))

    fun think(id: String, text: String) = row(item("reasoning", id, "text" to text))

    fun run(id: String = "run-1", status: String = "running", vararg more: Pair<String, Any?>): Run = ProtocolJson.plain.decodeFromJsonElement(
        Run.serializer(), json(mapOf("id" to id, "threadId" to "thread", "status" to status, "startedAt" to "2026-06-20T10:00:00.000Z") + more),
    )

    fun request(id: String, status: String, decision: String? = null, answers: Any? = null): RuntimeRequest = ProtocolJson.plain.decodeFromJsonElement(
        RuntimeRequest.serializer(),
        json(mapOf("id" to id, "status" to status, "decision" to decision) + if (answers == null) emptyMap() else mapOf("answers" to answers)),
    )

    fun subagent(id: String, vararg more: Pair<String, Any?>): Subagent = ProtocolJson.plain.decodeFromJsonElement(
        Subagent.serializer(),
        json(mapOf("id" to id, "threadId" to "thread", "runId" to "run-1", "status" to "completed", "updatedAt" to "2026-06-20T10:00:02.000Z") + more),
    )

    fun message(id: String, text: String): Message =
        ProtocolJson.plain.decodeFromJsonElement(Message.serializer(), json(mapOf("id" to id, "threadId" to "thread", "role" to "user", "text" to text)))
}
