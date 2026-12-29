// Which file is audio follows T3 Code packages/shared/src/mediaPreview.ts (AUDIO_MIME_TYPE_BY_EXTENSION) at 678a906e
// (MIT, see NOTICE).
package dev.terncode.feature.thread.view

/** Audio of messages: an attachment or `![](note.mp3)`, played in place by a small player (T3 ThreadInlineFilePreview). */
object AudioMarks {
    private val TYPES = mapOf(
        "mp3" to "audio/mpeg", "wav" to "audio/wav", "wave" to "audio/wav", "ogg" to "audio/ogg", "oga" to "audio/ogg", "flac" to "audio/flac",
        "aac" to "audio/aac", "m4a" to "audio/mp4", "m4b" to "audio/mp4", "m4r" to "audio/mp4", "opus" to "audio/ogg", "aiff" to "audio/aiff", "weba" to "audio/webm",
    )

    fun typeOf(name: String): String? {
        val clean = name.substringBefore('?').substringBefore('#')
        val dot = clean.lastIndexOf('.')
        return if (dot < 0) null else TYPES[clean.substring(dot + 1).lowercase()]
    }

    fun isAudio(mark: AttachmentMark): Boolean = !mark.image && typeOf(mark.name) != null
}
