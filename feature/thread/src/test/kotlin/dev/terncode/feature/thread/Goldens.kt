package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Timeline
import dev.terncode.feature.thread.view.Earlier
import dev.terncode.feature.thread.view.RowsMoved
import dev.terncode.feature.thread.view.ThreadView
import dev.terncode.feature.thread.view.ViewChange
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.Message
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.Visibility
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.ZoneOffset

data class TestView(
    override val rows: List<TimelineRow>,
    override val runs: List<Run> = emptyList(),
    override val requests: List<RuntimeRequest> = emptyList(),
    override val messages: List<Message> = emptyList(),
    override val phase: ViewPhase = ViewPhase.Live,
    override val earlier: Earlier = Earlier(),
    override val sequence: Long = 1,
    override val error: String? = null,
    override val threadId: String = "thread",
    override val subagents: List<Subagent> = emptyList(),
) : ThreadView

/** Without the folds of settled runs, which have tests of their own: every row of these is of one run that is over. */
internal fun timeline(folds: Boolean = false, today: () -> java.time.LocalDate = { java.time.LocalDate.of(2026, 6, 20) }) = Timeline(ZoneOffset.UTC, folds, today)

/** The canonical views of fixtures/core (VIEW.md), as T3's own reducer left them; read without the module that wrote them. */
object Goldens {
    private val root = File(System.getProperty("tern.fixtures"), "core")

    fun files(): List<File> = listOf("thread", "recorded").flatMap { File(root, it).listFiles()!!.toList() }
        .filter { it.name.endsWith(".txt") && it.useLines { lines -> lines.first().contains("threadId") } }.sortedBy { it.path }

    fun file(name: String) = File(root, "thread/$name.txt")

    /** The thread's view at every check of a session. */
    fun views(file: File): List<JsonObject> {
        var view = JsonObject(emptyMap())
        val out = ArrayList<JsonObject>()
        for (line in file.readLines()) {
            if (!line.startsWith("C ")) continue
            view = applied(view, Json.parseToJsonElement(line.drop(2)).jsonObject.getValue("view").jsonObject)
            out += view
        }
        return out
    }

    private fun applied(before: JsonObject, delta: JsonObject): JsonObject {
        val out = LinkedHashMap<String, JsonElement>(before)
        (delta["-"] as? JsonArray)?.forEach { out.remove(it.jsonPrimitive.content) }
        for ((key, value) in delta) {
            if (key == "-") continue
            out[key] = if (value is JsonArray) ranges(before[key] as? JsonArray, value) else value
        }
        return JsonObject(out)
    }

    private fun ranges(before: JsonArray?, delta: JsonArray) = JsonArray(
        delta.flatMap { e ->
            if (e !is JsonPrimitive) return@flatMap listOf(e)
            val (from, to) = e.content.split('-').map(String::toInt)
            before!!.subList(from, to + 1)
        },
    )
}

/** Makes protocol objects of a canonical view. What is equal in two views is one object, as the core has it. */
class GoldenReader {
    private val rows = HashMap<JsonElement, TimelineRow>()
    private val records = HashMap<Pair<String, JsonElement>, Any>()

    fun view(o: JsonObject): TestView = TestView(
        list(o, "rows").map { rows.getOrPut(it) { row(it.jsonObject) } },
        all(o, "runs", Run.serializer(), "threadId"),
        all(o, "runtimeRequests", RuntimeRequest.serializer()),
        all(o, "messages", Message.serializer(), "threadId"),
    )

    private fun list(o: JsonObject, key: String) = (o[key] as? JsonArray).orEmpty()

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> all(o: JsonObject, key: String, serializer: KSerializer<T>, vararg required: String): List<T> =
        list(o, key).map { records.getOrPut(key to it) { ProtocolJson.plain.decodeFromJsonElement(serializer, filled(it.jsonObject, *required)) } as T }

    private fun row(o: JsonObject) = TimelineRow(
        0,
        Visibility.entries.first { it.wire == o["visibility"]?.jsonPrimitive?.content.orEmpty() },
        o["sourceThreadId"]?.jsonPrimitive?.content.orEmpty(),
        o["sourceItemId"]?.jsonPrimitive?.content.orEmpty(),
        item(o.getValue("item").jsonObject),
    )

    /** A view leaves out what is empty; the wire has it. */
    private fun item(o: JsonObject): TurnItem {
        val type = o.getValue("type").jsonPrimitive.content
        val more = if (type == "command_execution") arrayOf("input") else emptyArray()
        val failure = if (type == "error" && "failure" !in o) JsonObject(o + ("failure" to JsonObject(emptyMap()))) else o
        return ProtocolJson.turnItems.decodeFromJsonElement(TurnItem.serializer(), filled(failure, *REQUIRED, *more))
    }

    private fun filled(o: JsonObject, vararg required: String) = JsonObject(required.associateWith { JsonPrimitive("") } + o)

    private companion object {
        val REQUIRED = arrayOf(
            "messageId", "text", "planId", "markdown", "requestId", "requestKind", "fileName", "checkpointId", "scopeId", "message",
            "contextHandoffId", "targetThreadId", "subagentId", "summary", "label", "reason", "secretStatus", "linkStatus", "feedbackStatus",
        )
    }
}

/** What a source would say about the way from one view to the next. Compares objects, as the core's bookkeeping does. */
fun changeBetween(a: TestView, b: TestView): ViewChange {
    val requests = a.requests != b.requests
    var head = 0
    while (head < minOf(a.rows.size, b.rows.size) && a.rows[head] === b.rows[head]) head++
    if (a.rows.size == b.rows.size) {
        val replaced = b.rows.indices.filter { a.rows[it] !== b.rows[it] }
        if (replaced.all { a.rows[it].sourceItemId == b.rows[it].sourceItemId }) return ViewChange(replaced = replaced.toIntArray(), requests = requests)
    }
    var tail = 0
    while (tail < minOf(a.rows.size, b.rows.size) - head && a.rows[a.rows.size - 1 - tail] === b.rows[b.rows.size - 1 - tail]) tail++
    return ViewChange(moved = listOf(RowsMoved(head, a.rows.size - head - tail, b.rows.size - head - tail)), requests = requests)
}
