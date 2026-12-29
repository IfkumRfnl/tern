package dev.terncode.live

import dev.terncode.feature.composer.model.Attachment

/** What is said under a message whose files are still going up. */
internal object UploadWords {
    /** Null: they are all there. */
    fun of(files: List<Attachment>): String? = percent(files)?.let { "Uploading ${if (files.size == 1) "the file" else "${files.size} files"}${of(it)}" }

    /** After "Waiting for". Null: they are all there. */
    fun waiting(files: List<Attachment>): String? = percent(files)?.let { "the upload${of(it)}" }

    /** What the phone's own buffer took counts as sent: near the end the number stands still, and says nothing true any more. */
    private fun of(percent: Long) = if (percent in 1..TRUE) ", $percent%" else ""

    private const val TRUE = 95L

    private fun percent(files: List<Attachment>): Long? {
        if (files.all { it.remoteId != null }) return null
        val size = files.sumOf { maxOf(it.size, 1L) }
        val sent = files.sumOf { maxOf(it.size, 1L) * (if (it.remoteId != null) 100 else it.progress) / 100 }
        return (sent * 100 / size).coerceIn(0, 99)
    }
}
