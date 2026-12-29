package dev.terncode.shell

import androidx.compose.ui.graphics.ImageBitmap
import dev.terncode.feature.files.Place
import dev.terncode.feature.prose.ProsePicture
import dev.terncode.feature.prose.ProsePictures
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.markdown.MediaSource
import dev.terncode.markdown.MediaSources

/**
 * The pictures of a markdown file of a machine, beside it in its folder (T3 `FileMarkdownPreview`): through the thread
 * when the file is one of a thread's, else as a file of the folder. One at an address on the web is fetched by the phone
 * through the guarded fetcher. A video is a tile that opens it.
 */
internal class FilePictures(private val pictures: Pictures, private val place: Place, private val directory: String, private val sheet: PictureSheet? = null) : ProsePictures {
    override fun of(href: String): ProsePicture? {
        val media = MediaSources.resolve(href, directory.ifEmpty { null }) ?: return null
        if (media.video) return if (media is MediaSource.Host) ProsePicture(media.name, video = true, ref = null) else null
        val mark = PictureMarks.ofFile(href, directory, directory, place.threadId.ifEmpty { null }) ?: return null
        return ProsePicture(mark.name, video = false, ref = mark)
    }

    override fun ready(picture: ProsePicture, side: Int): ImageBitmap? = (picture.ref as? AttachmentMark)?.let { pictures.ready(it, side) }

    override suspend fun load(picture: ProsePicture, side: Int): ImageBitmap? = (picture.ref as? AttachmentMark)?.let { pictures.load(it, side) }

    override fun open(picture: ProsePicture, all: List<ProsePicture>): Boolean = sheet?.open(pictures, picture, all) == true

    override val menu: ((ProsePicture) -> Unit)? get() = sheet?.let { it::menu }

    companion object {
        /** For the file at [path] of [place]; null for a file on this phone, or where the folder is not known. */
        fun of(app: AppModel, place: Place, path: String, full: String?, sheet: PictureSheet? = null): FilePictures? {
            if (place.environmentId.isEmpty() || full.isNullOrEmpty()) return null
            val backend = app.phone?.backend ?: return null
            val at = maxOf(full.lastIndexOf('/'), full.lastIndexOf('\\'))
            return if (at <= 0) null else FilePictures(backend.pictures.of(place.environmentId), place, full.substring(0, at), sheet)
        }
    }
}
