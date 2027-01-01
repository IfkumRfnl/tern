package dev.terncode.protocol.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral

/**
 * A nested value kept as the server wrote it and read only by the screen that shows it: no tree is built while a thread
 * opens. Its ids are always plain strings (the id table does not reach below a record, S1).
 */
@Serializable(RawJson.Codec::class)
class RawJson(val text: String) {
    /** Builds the tree at every call: keep it if it is needed twice. */
    fun parse(): JsonElement = Json.parseToJsonElement(text)

    override fun equals(other: Any?) = other is RawJson && other.text == text

    override fun hashCode() = text.hashCode()

    override fun toString() = text

    object Codec : KSerializer<RawJson> {
        override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

        override fun deserialize(decoder: Decoder) = RawJson((decoder as JsonDecoder).decodeJsonElement().toString())

        override fun serialize(encoder: Encoder, value: RawJson) = 
            (encoder as JsonEncoder).encodeJsonElement(value.parse().let { if (HUGE.containsMatchIn(value.text)) asWritten(it) else it })

        /** A number beyond double is JSON all the same, but is refused by the writer unless it is given as written. */
        @OptIn(ExperimentalSerializationApi::class)
        private fun asWritten(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { asWritten(it.value) })
            is JsonArray -> JsonArray(e.map(::asWritten))
            is JsonPrimitive -> if (!e.isString && e.content.toDoubleOrNull()?.isInfinite() == true) JsonUnquotedLiteral(e.content) else e
        }

        private val HUGE = Regex("[eE]\\+?\\d{3}")
    }
}
