// The shape of a file a message keeps, after T3 Code packages/contracts/src/chatAttachment.ts (ChatAttachment) at
// 678a906e (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.protocol.model.Attachment
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A queued message's file as it goes again in `queued-run.edit`, which replaces all of them. */
internal object QueuedFiles {
    fun json(a: Attachment): JsonObject = buildJsonObject {
        put("type", a.type)
        put("id", a.id)
        put("name", a.name ?: "File")
        put("mimeType", a.mimeType ?: "application/octet-stream")
        put("sizeBytes", a.sizeBytes ?: 0L)
        a.source?.let { put("source", it.parse()) }
    }
}
