// Which file of a message is a video follows T3 Code packages/shared/src/video.ts (videoMimeType,
// VIDEO_MIME_TYPE_BY_EXTENSION) and apps/mobile/src/features/threads/ThreadFeed.tsx (isMediaAttachment) at 2fe9f932
// (MIT, see NOTICE).
package dev.terncode.feature.thread.view

/** The videos of messages: an attachment T3 plays in place, or `![](clip.mp4)` written in a message ([PictureMarks.ofMarkdown]). */
object VideoMarks {
    private val TYPES = mapOf(
        "avi" to "video/x-msvideo",
        "m4v" to "video/mp4",
        "mkv" to "video/x-matroska",
        "mov" to "video/quicktime",
        "mp4" to "video/mp4",
        "ogv" to "video/ogg",
        "webm" to "video/webm",
    )

    /** `videoMimeType` by the name alone: the mark of an attachment keeps no type. Null for what is no video. */
    fun typeOf(name: String): String? {
        val dot = name.lastIndexOf('.')
        return if (dot < 0) null else TYPES[name.substring(dot + 1).lowercase()]
    }

    /**
     * A mark that is played, not drawn: one written in a message is marked so where it is made; an attachment is
     * known by its name, as T3 knows one whose type says nothing.
     */
    fun isVideo(mark: AttachmentMark): Boolean = !mark.image && (PictureMarks.sourceOf(mark) != null || typeOf(mark.name) != null)

    /** What the file is said to be, for the machine and for another app. */
    fun mimeOf(mark: AttachmentMark): String = typeOf(mark.name) ?: "video/mp4"
}
