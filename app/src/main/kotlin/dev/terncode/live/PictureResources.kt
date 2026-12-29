package dev.terncode.live

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.PictureSource
import java.io.File
import java.io.IOException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** How a picture that is no attachment comes to the phone: what `assets.createUrl` is asked for (T3 `AssetResource`), or its own bytes. */
internal object PictureResources {
    /** Null for an attachment, which has its own way, and for one written into its address. */
    fun of(picture: AttachmentMark): JsonObject? = when (val source = PictureMarks.sourceOf(picture)) {
        is PictureSource.Media -> buildJsonObject {
            put("_tag", "media-file")
            put("threadId", source.threadId)
            put("path", source.path)
            put("disposition", "attachment")
            if (source.hostOnly) put("hostOnly", true)
        }
        is PictureSource.Output -> buildJsonObject {
            put("_tag", "tool-output-image")
            put("threadId", source.threadId)
            put("itemId", source.itemId)
            put("index", source.index)
        }
        is PictureSource.Folder -> buildJsonObject {
            put("_tag", "draft-workspace-file")
            put("cwd", source.cwd)
            put("path", source.path)
            put("disposition", "attachment")
        }
        is PictureSource.App -> buildJsonObject {
            put("_tag", "native-app-icon")
            putJsonObject("app") {
                put("_tag", if (source.id.isNotEmpty()) "app-id" else "display-name")
                if (source.id.isNotEmpty()) put("appId", source.id) else put("displayName", source.name)
            }
        }
        is PictureSource.Inline, is PictureSource.Web, null -> null
    }

    /** The address of a picture on the web; null for any other. */
    fun webOf(picture: AttachmentMark): String? = (PictureMarks.sourceOf(picture) as? PictureSource.Web)?.url

    /** Writes a picture that is written into its address; false for any other, or when it could not be written. */
    fun writeInline(picture: AttachmentMark, into: File): Boolean {
        val inline = PictureMarks.sourceOf(picture) as? PictureSource.Inline ?: return false
        return try {
            into.parentFile?.mkdirs()
            into.writeBytes(inline.bytes)
            true
        } catch (_: IOException) {
            false
        }
    }

    fun isInline(picture: AttachmentMark): Boolean = PictureMarks.isInline(picture)

    /** A short key for a mark whose id may be a whole `data:` address. The hash of a string is kept with it, so this costs nothing the second time. */
    fun keyOf(picture: AttachmentMark): String {
        val id = picture.id
        return if (id.length <= LONG_ID) id else "${id.length}/${id.hashCode()}/${id.takeLast(LONG_ID / 8)}"
    }

    private const val LONG_ID = 512
}
