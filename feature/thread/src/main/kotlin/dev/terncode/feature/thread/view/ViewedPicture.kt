package dev.terncode.feature.thread.view

/**
 * A picture of the workspace that a tool opened, as a mark the pictures load like an attachment: by its thread and path
 * (`assets.createUrl` with a `media-file`), since the machine no longer sends its bytes.
 */
object ViewedPicture {
    private const val PREFIX = "viewed\u0000"
    private const val SPLIT = '\u0000'

    fun mark(threadId: String, path: String): AttachmentMark =
        AttachmentMark(PREFIX + threadId + SPLIT + path, path.substringAfterLast('/').substringAfterLast('\\'), image = true)

    /** Its thread and path; null for an attachment. */
    fun of(mark: AttachmentMark): Pair<String, String>? {
        if (!mark.id.startsWith(PREFIX)) return null
        val rest = mark.id.substring(PREFIX.length)
        val at = rest.indexOf(SPLIT)
        return if (at <= 0) null else rest.substring(0, at) to rest.substring(at + 1)
    }
}
