package dev.terncode.protocol

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Recordings made by `tern record` and `tern probe` against the isolated server, read with a plain JSON tree. */
object Fixtures {
    private val root = File(checkNotNull(System.getProperty("tern.fixtures")))

    class Entry(val line: JsonObject) {
        val text: String? get() = line["text"]?.jsonPrimitive?.content
        val incoming get() = line["dir"]?.jsonPrimitive?.content == "<"
        val outgoing get() = line["dir"]?.jsonPrimitive?.content == ">"
        val socket get() = line["s"]?.jsonPrimitive?.int
        val parts get() = line["parts"]?.jsonArray?.map { it.jsonPrimitive.int }
    }

    fun file(path: String) = root.resolve(path)

    fun sessions(): List<String> = root.resolve("sessions").list()!!.map { it.removeSuffix(".jsonl") }.sorted()

    fun entries(path: String): List<Entry> = file(path).readLines().filter { it.isNotEmpty() }.map { Entry(Json.parseToJsonElement(it).jsonObject) }

    fun golden(name: String): JsonElement = Json.parseToJsonElement(file("golden/$name.json").readText())

    /** The frames of one message: a server sends those that waited for one another as an array. */
    fun frames(text: String): List<JsonObject> = when (val message = Json.parseToJsonElement(text)) {
        is JsonArray -> message.map { it.jsonObject }
        is JsonObject -> listOf(message)
        else -> emptyList()
    }

    /** Values of every subscription to [tag], per subscription in the order they were opened, as raw text slices. */
    fun values(session: String, tag: String): List<List<String>> {
        val open = LinkedHashMap<String, MutableList<String>>()
        for (e in entries("sessions/$session.jsonl")) {
            for (frame in frames(e.text ?: continue)) when {
                e.outgoing && frame.str("_tag") == "Request" && frame.str("tag") == tag -> open["${e.socket}/${frame.str("id")}"] = ArrayList()
                e.incoming && frame.str("_tag") == "Chunk" ->
                    open["${e.socket}/${frame.str("requestId")}"]?.addAll(frame.getValue("values").jsonArray.map { it.toString() })
            }
        }
        return open.values.toList()
    }

    const val THREAD = "orchestration.subscribeThread"
    const val SHELL = "orchestration.subscribeShell"
}

fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.content

/**
 * Differences between what we decoded ([ours], re-encoded) and what T3 says ([theirs]), over the fields we model.
 * A field T3 leaves out must be absent or a neutral default on our side.
 */
fun differences(ours: JsonElement, theirs: JsonElement?, path: String = "$"): List<String> = when {
    theirs == null -> if (neutral(ours)) emptyList() else listOf("$path: we have $ours, T3 has nothing")
    ours is JsonObject && theirs is JsonObject -> ours.flatMap { (k, v) -> differences(v, theirs[k], "$path.$k") }
    ours is JsonArray && theirs is JsonArray ->
        if (ours.size != theirs.size) listOf("$path: ${ours.size} elements, T3 has ${theirs.size}")
        else ours.indices.flatMap { differences(ours[it], theirs[it], "$path[$it]") }
    ours == theirs -> emptyList()
    else -> listOf("$path: ours ${ours.toString().take(120)}, T3 ${theirs.toString().take(120)}")
}

private fun neutral(e: JsonElement): Boolean = when (e) {
    is JsonArray -> e.isEmpty()
    is JsonObject -> e.values.all(::neutral)
    is JsonPrimitive -> e.content in setOf("null", "", "false", "0")
}
