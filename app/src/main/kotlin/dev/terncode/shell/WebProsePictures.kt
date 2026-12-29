// Pictures and videos of a pull request's and an issue's text after T3 Code apps/mobile/src/features/pull-requests/
// PullRequestMedia.tsx and packages/client-runtime/src/pullRequestMarkdown.ts (makePullRequestMediaKindAtom) at bd8b92385
// (MIT, see NOTICE).
package dev.terncode.shell

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.prose.ProsePicture
import dev.terncode.feature.prose.ProsePictures
import dev.terncode.feature.thread.ui.VideoPlace
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.PictureSource
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.feature.thread.view.VideoMarks
import dev.terncode.live.WebFetch
import dev.terncode.markdown.MediaSource
import dev.terncode.markdown.MediaSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What is written in a pull request's text and comments, as T3's `PullRequestMarkdown` shows it: only what is at an
 * `http(s)` address, fetched by the phone through the guarded fetcher (or by the machine, from a private repository) and
 * kept with the machine's other pictures. Any other stays a link.
 */
internal class WebProsePictures(private val pictures: Pictures, private val sheet: PictureSheet? = null) : ProsePictures {
    override fun of(href: String): ProsePicture? {
        if (!WEB.containsMatchIn(href.trim().removePrefix("<"))) return null
        val address = href.removeSuffix(ProsePictures.UNSURE)
        val media = MediaSources.resolve(address, null) as? MediaSource.Direct
        val mark = (if (media?.video == true) PictureMarks.web(media.uri, media.name, video = true) else PictureMarks.ofDirect(address)) ?: return null
        return ProsePicture(mark.name, VideoMarks.isVideo(mark), mark, sure = address.length == href.length)
    }

    override fun ready(picture: ProsePicture, side: Int): ImageBitmap? = markOf(picture)?.let { if (it.image) pictures.ready(it, side) else pictures.poster(it) }

    override suspend fun load(picture: ProsePicture, side: Int): ImageBitmap? = markOf(picture)?.let { if (it.image) pictures.load(it, side) else pictures.loadPoster(it) }

    override fun open(picture: ProsePicture, all: List<ProsePicture>): Boolean {
        val mark = markOf(picture) ?: return false
        return (if (mark.image) sheet?.open(pictures, picture, all) else sheet?.play(pictures, mark, 0)) == true
    }

    override val menu: ((ProsePicture) -> Unit)? get() = sheet?.let { it::menu }

    override val player: (@Composable (Theme, ProsePicture, String, Modifier) -> Unit) = { theme, picture, label, modifier ->
        val video = videoOf(picture)
        if (video != null) VideoPlace(theme, pictures, video, label, modifier, sheet?.let { s -> { s.menu(ProsePicture(video.name, true, video)) } }) { v, at -> sheet?.play(pictures, v, at) }
    }

    override fun isVideo(picture: ProsePicture): Boolean? = addressOf(picture)?.let(kinds::get)

    /** The server's word for it; where that needs the machine's credential, what came of it. */
    override suspend fun look(picture: ProsePicture): Boolean? {
        val mark = markOf(picture) ?: return null
        val address = addressOf(picture) ?: return null
        kinds[address]?.let { return it }
        val type = withContext(Dispatchers.IO) { WebFetch.Types.type(address) }.orEmpty()
        val isVideo = when {
            type.startsWith("video/") -> true
            type.startsWith("image/") -> false
            pictures.load(mark, SMALL) != null -> false
            videoOf(picture)?.let { pictures.loadPoster(it) } != null -> true
            else -> return null
        }
        if (kinds.size >= MOST_KINDS) kinds.clear()
        kinds[address] = isVideo
        return isVideo
    }

    private fun markOf(picture: ProsePicture) = picture.ref as? AttachmentMark

    private fun addressOf(picture: ProsePicture): String? = (markOf(picture)?.let(PictureMarks::sourceOf) as? PictureSource.Web)?.url

    private fun videoOf(picture: ProsePicture): AttachmentMark? = addressOf(picture)?.let { PictureMarks.web(it, picture.name, video = true) }

    private companion object {
        val WEB = Regex("^https?://", RegexOption.IGNORE_CASE)
        const val SMALL = 64
        const val MOST_KINDS = 256

        /** By address: which are videos. Main thread. */
        val kinds = HashMap<String, Boolean>()
    }
}
