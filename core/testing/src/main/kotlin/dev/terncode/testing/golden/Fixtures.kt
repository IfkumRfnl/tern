package dev.terncode.testing.golden

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Goldens and recordings, from the resources of this module. */
object Fixtures {
    fun text(path: String): String =
        requireNotNull(Fixtures::class.java.getResourceAsStream("/fixtures/$path")) { "no fixture $path" }.use { it.reader().readText() }

    /** Names of the sessions of one kind: `thread`, `shell` or `recorded`. The list is in coverage.json. */
    fun sessions(kind: String): List<String> =
        Json.parseToJsonElement(text("core/coverage.json")).jsonObject.getValue("sessions").jsonObject.keys
            .filter { it.startsWith("$kind/") }.map { it.removePrefix("$kind/") }

    private val recordings = HashMap<String, Recording>()

    @Synchronized
    fun recording(path: String): Recording = recordings.getOrPut(path) { Recording.read(text(path)) }
}

/** The raw stream values and history pages of a file under fixtures/sessions or fixtures/frames. */
class Recording(private val streams: Map<String, List<String>>, val historyPages: List<String>) {
    fun values(socket: Int, request: String): List<String> = streams.getValue("$socket/$request")

    companion object {
        fun read(text: String): Recording {
            val streams = LinkedHashMap<String, MutableList<String>>()
            val pages = ArrayList<String>()
            for (line in text.lineSequence().filter { it.isNotEmpty() }) {
                val entry = Json.parseToJsonElement(line).jsonObject
                val body = entry["text"]?.jsonPrimitive?.contentOrNull
                val http = entry["http"]?.jsonPrimitive?.contentOrNull
                if (body != null && http != null && "/history?" in http && entry["status"]?.jsonPrimitive?.int == 200) pages += body
                if (body == null || entry["dir"]?.jsonPrimitive?.contentOrNull != "<") continue
                // Frames that waited for one another come as an array.
                for (frame in if (body.startsWith("[")) RawJson.elements(body, 0) else listOf(body)) {
                    if (!frame.startsWith("{\"_tag\":\"Chunk\"")) continue
                    streams.getOrPut("${entry.getValue("s").jsonPrimitive.int}/${chunkRequest(frame)}") { ArrayList() } += chunkValues(frame)
                }
            }
            return Recording(streams, pages)
        }

        private fun chunkRequest(frame: String): String =
            Json.parseToJsonElement(frame.substring(0, frame.indexOf(",\"values\"")) + "}").jsonObject.getValue("requestId").jsonPrimitive.content

        private fun chunkValues(frame: String): List<String> = RawJson.elements(frame, frame.indexOf("\"values\":") + "\"values\":".length)
    }
}

/** Cuts array elements out of JSON text without reprinting them: the cores get the very characters of the wire. */
object RawJson {
    /** The elements of the array that starts at [start]. */
    fun elements(text: String, start: Int): List<String> {
        require(text[start] == '[') { "no array at $start" }
        val out = ArrayList<String>()
        var depth = 0
        var from = start + 1
        var inString = false
        var i = start
        while (i < text.length) {
            val c = text[i]
            when {
                inString && c == '\\' -> i++
                c == '"' -> inString = !inString
                inString -> Unit
                c == '[' || c == '{' -> depth++
                c == ',' && depth == 1 -> { out += text.substring(from, i); from = i + 1 }
                c == ']' || c == '}' -> if (--depth == 0) {
                    if (i > from) out += text.substring(from, i)
                    return out
                }
            }
            i++
        }
        error("the array does not end")
    }

    fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    fun kind(value: String): String = parse(value)["kind"]?.jsonPrimitive?.contentOrNull.orEmpty()

    /** The sequence of an event or change; null for markers and snapshots. */
    fun sequence(value: String): Long? = parse(value)["sequence"]?.jsonPrimitive?.content?.toLong()

    /** The cursor a snapshot sets; null for anything else. */
    fun snapshotSequence(value: String): Long? {
        val o = parse(value)
        return (o["snapshotSequence"] ?: o["snapshot"]?.jsonObject?.get("snapshotSequence"))?.jsonPrimitive?.content?.toLong()
    }

    fun isEnrichment(value: String): Boolean = parse(value)["resolvedRepositoryIdentityRoots"]?.jsonArray != null
}
