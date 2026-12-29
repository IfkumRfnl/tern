package dev.terncode.sync

import dev.terncode.protocol.model.RawJson
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement

/** A value the decoder passed on unread. It can come from a cache of another version, so it is not taken for JSON on trust. */
internal fun RawJson.parseOrNull(): JsonElement? = try {
    parse()
} catch (_: SerializationException) {
    null
}
