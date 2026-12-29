// Ported from T3 Code packages/contracts/src/orchestrationV2IdTable.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.protocol.json

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * An id at record level: the keys `id`, `*Id` and `*Ids` of a record and of its `item`. Deeper ids stay plain
 * strings, because the server's rule does not reach them. Use [String] for those.
 */
typealias Id = @Serializable(IdSerializer::class) String

/** The table of the response being decoded on this thread, or null when ids are written out. */
internal object IdScope {
    private val current = ThreadLocal<Array<String>?>()

    fun table(): Array<String>? = current.get()

    inline fun <T> with(table: Array<String>?, block: () -> T): T {
        if (table == null) return block()
        val before = current.get()
        current.set(table)
        try {
            return block()
        } finally {
            current.set(before)
        }
    }
}

/** With a table in scope the server has replaced every record-level id by an index, so a number is read. */
object IdSerializer : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("dev.terncode.Id", PrimitiveKind.STRING)

    override fun deserialize(decoder: Decoder): String {
        val table = IdScope.table() ?: return decoder.decodeString()
        val index = decoder.decodeInt()
        if (index !in table.indices) throw IdTableException("id index $index outside a table of ${table.size}")
        return table[index]
    }

    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
}

class IdTableException(message: String) : RuntimeException(message)

object IdTable {
    private const val KEY = "\"ids\":["
    private val entries = ListSerializer(JsonPrimitive.serializer())

    /**
     * The table, which the server appends as the object's last member. Found from the tail: a match inside a
     * string is impossible because its quotes would be escaped, and a nested `ids` does not end the object.
     */
    fun read(json: Json, text: String): Array<String>? {
        val at = text.lastIndexOf(KEY)
        if (at < 1) return null
        val start = at + KEY.length - 1
        val end = JsonScan.endOfValue(text, start)
        val close = JsonScan.skipSpace(text, end)
        if (close >= text.length || text[close] != '}' || JsonScan.skipSpace(text, close + 1) != text.length) return null
        return json.decodeFromString(entries, text.substring(start, end)).let { list -> Array(list.size) { list[it].content } }
    }

    /**
     * Expands a whole response as a tree, exactly as the official client does. The slow path, used when the
     * typed decode meets an id it cannot read, and by tests as the reference. [container] is the member that
     * holds the records, or null when they are at the top level.
     */
    fun expand(value: JsonObject, container: String?): JsonObject {
        val ids = value["ids"] as? JsonArray ?: return value
        val rest = JsonObject(value - "ids")
        if (container == null) return expandContainer(rest, ids)
        val target = rest[container] as? JsonObject ?: return rest
        return JsonObject(rest + (container to expandContainer(target, ids)))
    }

    private fun expandContainer(value: JsonObject, ids: JsonArray) = JsonObject(value.mapValues { (_, v) ->
        when (v) {
            is JsonArray -> JsonArray(v.map { if (it is JsonObject) expandRecord(it, ids) else it })
            is JsonObject -> expandRecord(v, ids)
            else -> v
        }
    })

    private fun expandRecord(record: JsonObject, ids: JsonArray): JsonObject = JsonObject(record.mapValues { (key, v) ->
        when {
            v is JsonPrimitive && (key == "id" || key.endsWith("Id")) -> lookup(v, ids)
            v is JsonArray && key.endsWith("Ids") -> JsonArray(v.map { lookup(it, ids) })
            v is JsonObject && key == "item" -> expandRecord(v, ids)
            else -> v
        }
    })

    private fun lookup(value: JsonElement, ids: JsonArray): JsonElement {
        if (value !is JsonPrimitive || value.isString) return value
        val index = value.intOrNull ?: return value
        return ids.getOrNull(index) ?: throw IdTableException("id index $index outside a table of ${ids.size}")
    }
}

/** For `*Ids` lists at record level. */
object IdListSerializer : KSerializer<List<String>> by ListSerializer(IdSerializer)
