package dev.terncode.feature.thread.view

import androidx.compose.ui.graphics.ImageBitmap
import java.io.File

/** The pictures of a thread's messages. [side]: how long the shorter side is to be, in pixels, if the picture is that large. */
interface Pictures {
    /** Main thread, at once: what is in memory. */
    fun ready(picture: AttachmentMark, side: Int): ImageBitmap?

    /** Null: the machine is not there, or it is no picture. */
    suspend fun load(picture: AttachmentMark, side: Int): ImageBitmap?

    /** After [load] brought nothing for the [tries]th time from 0: comes back when another try may help. False: none will. */
    suspend fun again(tries: Int): Boolean = false

    /** A picture of the workspace, fetched again when [revision] is new for it (the agent may have rewritten it). */
    suspend fun reload(picture: AttachmentMark, side: Int, revision: String): ImageBitmap? = load(picture, side)

    /** A video's first frame ([VideoMarks]), main thread, at once: what is in memory. */
    fun poster(video: AttachmentMark): ImageBitmap? = null

    /** Its first frame, for which only a little of it is read, as T3 reads one for its poster. Null when it does not come. */
    suspend fun loadPoster(video: AttachmentMark): ImageBitmap? = null

    /** The video's copy on the phone, to play: a small one on the web is fetched for it now. Null when there is none; then [stream]. */
    suspend fun video(video: AttachmentMark): File? = null

    /** One that [video] does not bring, of any size: played while it comes. Null: there is no such way. */
    fun stream(video: AttachmentMark): VideoStream? = null
}

/** As [Pictures.load], and tried again as long as that may help: a line that was lost brings the picture when it is back. */
internal suspend fun Pictures.await(picture: AttachmentMark, side: Int): ImageBitmap? {
    var tries = 0
    while (true) {
        load(picture, side)?.let { return it }
        if (!again(tries++)) return null
    }
}
