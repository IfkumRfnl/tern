package dev.terncode.sync

import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.ShellProject
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.ThreadProjection
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.ThreadState
import dev.terncode.testing.golden.Fixtures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The state in the form of VIEW.md: the fields of fixtures/core/view.json, taken from the encoded state. */
object CanonicalView {
    private val json = Json(ProtocolJson.turnItems) { encodeDefaults = true }
    private val spec = Json.parseToJsonElement(Fixtures.text("core/view.json")).jsonObject.getValue("spec").jsonObject
    private val itemSpecs = spec.getValue("items").jsonObject

    private val collections = listOf(
        "runs", "attempts", "nodes", "subagents", "providerSessions", "providerThreads", "providerTurns", "runtimeRequests", "messages",
        "checkpoints", "checkpointScopes", "contextTransfers",
    )

    fun thread(state: ThreadState): String {
        val out = HashMap<String, JsonElement>()
        out["sync"] = JsonPrimitive(state.status.name.lowercase())
        out["history"] = JsonObject(mapOf("historyCursor" to JsonPrimitive(state.history.historyCursor), "hasMoreHistory" to JsonPrimitive(state.history.hasMoreHistory)))
        val data = state.data
        if (data != null) {
            val p = json.encodeToJsonElement(ThreadProjection.serializer(), data.toProjection()).jsonObject
            out["thread"] = pick(p.getValue("thread"), spec.getValue("thread").jsonArray)
            out["updatedAt"] = p.getValue("updatedAt")
            for (name in collections) out[name] = JsonArray(p.getValue(name).jsonArray.map { pick(it, spec.getValue(name).jsonArray) })
            out["items"] = JsonArray(p.getValue("turnItems").jsonArray.map(::item))
            out["rows"] = JsonArray(p.getValue("visibleTurnItems").jsonArray.map { row ->
                JsonObject(pick(row, spec.getValue("row").jsonArray).jsonObject + ("item" to item(row.jsonObject.getValue("item"))))
            })
        }
        return sorted(JsonObject(out)).toString()
    }

    private fun item(item: JsonElement): JsonElement {
        val type = item.jsonObject.getValue("type").jsonPrimitive.content
        return pick(item, JsonArray(spec.getValue("item").jsonArray + itemSpecs.getValue(type).jsonArray))
    }

    fun shell(state: ShellState): String {
        val out = HashMap<String, JsonElement>()
        out["sync"] = JsonPrimitive(state.status.name.lowercase())
        state.data?.let { data ->
            out["olderSettled"] = data.olderSettled?.parse() ?: JsonNull
            out["threads"] = JsonArray(data.threads.sortedBy { it.id }.map { pick(json.encodeToJsonElement(ShellThread.serializer(), it), spec.getValue("shellThread").jsonArray) })
            out["projects"] = JsonArray(data.projects.sortedBy { it.id }.map { pick(json.encodeToJsonElement(ShellProject.serializer(), it), spec.getValue("shellProject").jsonArray) })
        }
        return sorted(JsonObject(out)).toString()
    }

    private fun pick(value: JsonElement, spec: JsonArray): JsonElement {
        if (value !is JsonObject) return JsonNull
        val out = HashMap<String, JsonElement>()
        for (entry in spec) {
            if (entry is JsonPrimitive) out[entry.content] = value[entry.content] ?: JsonNull
            else entry.jsonArray.let { (name, inner) -> out[name.jsonPrimitive.contentOrNull!!] = pick(value[name.jsonPrimitive.content] ?: JsonNull, inner.jsonArray) }
        }
        return JsonObject(out)
    }

    private fun sorted(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.entries.sortedBy { it.key }.associate { it.key to sorted(it.value) })
        is JsonArray -> JsonArray(value.map(::sorted))
        else -> value
    }
}
