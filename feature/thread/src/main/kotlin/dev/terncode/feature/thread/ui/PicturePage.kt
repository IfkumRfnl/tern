// The pictures of one message as one gallery follows T3 Code apps/mobile/src/features/threads/messageImageGallery.ts and
// apps/mobile/src/lib/filePreviewGallery.ts (filePreviewGallery), and what can be done with one picture follows
// apps/mobile/src/state/mediaActions.ts, at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Chip
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.picture.ZoomedPicture
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Pictures

/** What can be done with one picture of a message, as T3 offers it for an attachment, and a copy for the clipboard. */
enum class PictureAct { Save, Share, Copy }

/** The pictures a gallery shows, and the one it opens at. */
class Gallery(val pictures: List<AttachmentMark>, val start: Int) {
    companion object {
        /**
         * The pictures of [message] in their order, each once, with [chosen] among them: what is no picture is left out,
         * and a chosen one that is not there goes first.
         */
        fun of(chosen: AttachmentMark, message: List<AttachmentMark>): Gallery {
            if (!chosen.image) return Gallery(listOf(chosen), 0)
            val seen = HashSet<String>()
            val all = ArrayList<AttachmentMark>()
            for (file in message) if (file.image && seen.add(file.id)) all += if (file.id == chosen.id) chosen else file
            if (chosen.id !in seen) all.add(0, chosen)
            return Gallery(all, all.indexOfFirst { it.id == chosen.id })
        }
    }
}

/**
 * One picture after the other, by a swipe, under a bar with its name and where it stands, and T3's actions below. The
 * one viewer of pictures: a message's in the thread and a pull request's are the same page.
 */
@Composable
fun PictureGallery(
    theme: Theme,
    pictures: Pictures?,
    gallery: Gallery,
    act: (AttachmentMark, PictureAct) -> Unit,
    onBack: () -> Unit,
) {
    val pager = rememberPagerState(gallery.start) { gallery.pictures.size }
    // One zoomed in is moved by a finger, not swiped away.
    var zoomed by remember(gallery) { mutableStateOf(false) }
    val now = gallery.pictures[pager.currentPage.coerceIn(0, gallery.pictures.lastIndex)]
    Column(Modifier.fillMaxSize()) {
        GalleryBar(theme, now.name, if (gallery.pictures.size > 1) "${pager.currentPage + 1} of ${gallery.pictures.size}" else "", onBack)
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = !zoomed, key = { gallery.pictures[it].id }) { page ->
            val shown = pager.currentPage == page
            PictureView(theme, pictures, gallery.pictures[page], Modifier.fillMaxSize()) { if (shown) zoomed = it }
        }
        Row(Modifier.fillMaxWidth().sheetBottom(12.dp).padding(start = 16.dp, top = 9.dp, end = 16.dp), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            Chip(theme, "Save image", icon = Icons.ArrowDown) { act(now, PictureAct.Save) }
            Chip(theme, "Copy", icon = Icons.Copy) { act(now, PictureAct.Copy) }
            Chip(theme, "Share", icon = Icons.ShareNodes) { act(now, PictureAct.Share) }
        }
    }
}

@Composable
internal fun GalleryBar(theme: Theme, title: String, quiet: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).defaultMinSize(minHeight = 56.dp).padding(start = 4.dp, end = 16.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        IconButton(theme, Icons.Back, "Back", size = 22.dp, onClick = onBack)
        Text(title, Type.titleM, theme.text.primary, Modifier.weight(1f, fill = false).semantics { heading() }, maxLines = 1)
        if (quiet.isNotEmpty()) Text(quiet, Type.ui(17f, 22f, 400, -0.2f), theme.text.tertiary, maxLines = 1)
    }
}

/** One picture: two fingers zoom, one moves it once it is zoomed, two taps zoom in and out. [onZoom]: whether it is zoomed in. */
@Composable
internal fun PictureView(theme: Theme, pictures: Pictures?, picture: AttachmentMark, modifier: Modifier, onZoom: (Boolean) -> Unit = {}) {
    BoxWithConstraints(modifier.clipToBounds(), Alignment.Center) {
        val side = minOf(constraints.maxWidth, constraints.maxHeight) * DETAIL
        var round by remember(picture) { mutableIntStateOf(0) }
        var seen by remember(picture) { mutableStateOf(pictures?.ready(picture, side)) }
        var failed by remember(picture) { mutableStateOf(false) }
        LaunchedEffect(picture, side, round) {
            failed = false
            if (seen == null) seen = pictures?.load(picture, side)
            failed = seen == null
        }
        val shown = seen
        when {
            shown != null -> ZoomedPicture(shown, picture.name, Modifier.fillMaxSize(), onZoom)
            failed -> Box(Modifier.padding(32.dp)) { Button(theme, "Could not be loaded. Try again") { round++ } }
            else -> Text("Loading…", Type.bodyM, theme.text.secondary)
        }
    }
}

/** Sharp at some zoom, and not all of a large photo in memory. */
private const val DETAIL = 2
