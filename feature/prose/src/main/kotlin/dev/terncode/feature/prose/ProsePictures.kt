package dev.terncode.feature.prose

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.markdown.ImageBlock
import dev.terncode.markdown.MediaSources

/** The pictures and videos written in a text (`![](src)`), which the host finds and loads. */
interface ProsePictures {
    /** What `![](href)` shows; null: it stays a link. */
    fun of(href: String): ProsePicture?

    /** Main thread, at once: what is in memory. [side]: the shorter side in pixels, if the picture is that large. */
    fun ready(picture: ProsePicture, side: Int): ImageBitmap?

    /** Null: it did not come. */
    suspend fun load(picture: ProsePicture, side: Int): ImageBitmap?

    /** Opens [picture] among [all] of its text, in the app's gallery; false: its address is opened instead. */
    fun open(picture: ProsePicture, all: List<ProsePicture>): Boolean = false

    /** What can be done with it (save, copy, share), on a long press; null where nothing. */
    val menu: ((ProsePicture) -> Unit)? get() = null

    /** A video in its place, under its name; null where none is played: it is a tile that opens its address. */
    val player: (@Composable (Theme, ProsePicture, String, Modifier) -> Unit)? get() = null

    /** What is known of one that is not [ProsePicture.sure], at once: whether it is a video. */
    fun isVideo(picture: ProsePicture): Boolean? = null

    /** Asks for it. Null: it is neither a picture nor a video, or could not be asked. */
    suspend fun look(picture: ProsePicture): Boolean? = null

    companion object {
        /** After an address that does not say whether it is a picture or a video: until that is known it stays a link. */
        const val UNSURE = "#picture-or-video"
    }
}

/** The pictures of the text being drawn, in their order (T3 `markdownImageSources`), for the gallery that a tap opens. */
internal val LocalProseGallery = compositionLocalOf<() -> List<ProsePicture>> { { emptyList() } }

/** [ref]: the host's own handle of it. [sure]: what it is was said; else [ProsePictures.look] finds out. */
class ProsePicture(val name: String, val video: Boolean, val ref: Any?, val sure: Boolean = true)

/**
 * A picture as T3's `FileMarkdownPreview` shows one: a 16:9 place while it comes, then as large as it is, the room or
 * 480 by 480; "Image unavailable" when it does not come. A tap opens it among the pictures of its text, or what it names;
 * a long press offers what can be done with it.
 */
@Composable
internal fun PictureBlock(theme: Theme, pictures: ProsePictures, picture: ProsePicture, b: ImageBlock, onLink: (String) -> Unit, modifier: Modifier) {
    val href = b.target.href.removeSuffix(ProsePictures.UNSURE)
    val label = b.alt.ifEmpty { picture.name }
    val isVideo by produceState(if (picture.sure) picture.video else pictures.isVideo(picture), picture) { if (value == null) value = pictures.look(picture) }
    if (isVideo == null) return Text(label, Type.bodyL, theme.accent.text, modifier.tap(theme, Press, role = Role.Button) { onLink(href) }, maxLines = 1)
    if (isVideo == true) {
        val player = pictures.player ?: return VideoTile(theme, label) { onLink(href) }
        return BoxWithConstraints(modifier) { player(theme, picture, label, Modifier.width(minOf(maxWidth.value, MediaSources.MOST_SIDE).dp).aspectRatio(16f / 9f)) }
    }
    BoxWithConstraints(modifier) {
        val room = minOf(maxWidth.value, MediaSources.MOST_SIDE)
        val density = LocalDensity.current.density
        val side = (room * density).toInt()
        val shown by produceState(pictures.ready(picture, side)?.let { Shown(it, false) }, picture, side) {
            if (value == null) value = Shown(pictures.load(picture, side), true)
        }
        val bitmap = shown?.bitmap
        val size = bitmap?.let { MediaSources.displaySize(it.width / density, it.height / density, room) }
        // What is written into its address has nothing to open.
        val gallery = LocalProseGallery.current
        val menu = pictures.menu?.takeIf { bitmap != null }?.let { m -> { m(picture) } }
        val open = if (href.startsWith("data:", ignoreCase = true)) Modifier
        else Modifier.tap(theme, Press, role = Role.Image, label = label, onLongClick = menu) { if (!pictures.open(picture, gallery())) onLink(href) }
        if (bitmap != null && size != null) {
            Image(bitmap, label, open.size(size.first.dp, size.second.dp).clip(Shape), contentScale = ContentScale.Fit)
        } else {
            Box(open.width(room.dp).aspectRatio(16f / 9f).surface(theme.bg.inset, theme.stroke.subtle, Radius.input).padding(12.dp), Alignment.Center) {
                if (shown?.done == true) Text("Image unavailable", Centred, theme.text.tertiary, maxLines = 2)
                else Icon(Icons.Image, theme.text.tertiary, size = 24.dp)
            }
        }
    }
}

@Composable
private fun VideoTile(theme: Theme, label: String, open: () -> Unit) {
    Row(
        Modifier.tap(theme, Press, label = "Play $label", onClick = open).surface(theme.bg.inset, theme.stroke.subtle, Radius.input).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Monitor, theme.text.secondary, size = 18.dp)
        Spacer(Modifier.width(8.dp))
        Text(label, Type.labelM, theme.text.primary, maxLines = 1)
    }
}

/** [done]: loading is over, whether it came or not. */
private class Shown(val bitmap: ImageBitmap?, val done: Boolean)

private val Shape = RoundedCornerShape(Radius.input)
private val Press = PressLook(radius = Radius.input)
private val Centred: TextStyle = Type.labelS.copy(textAlign = TextAlign.Center)

/** The pictures of [text] that load here, each once, videos left out. */
internal fun galleryOf(text: ProseText, pictures: ProsePictures?): List<ProsePicture> {
    if (pictures == null) return emptyList()
    val seen = HashSet<String>()
    return text.blocks.filterIsInstance<ImageBlock>().filter { seen.add(it.target.href) }.mapNotNull { pictures.of(it.target.href) }.filter { !it.video && it.sure }
}
