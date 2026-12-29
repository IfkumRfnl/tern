package dev.terncode.feature.thread.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.page.paneWidth
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.AttachmentsBlock
import dev.terncode.feature.thread.model.PictureBlock
import dev.terncode.feature.thread.text.PictureDrawn
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.PictureSizes
import dev.terncode.feature.thread.view.PictureSource
import dev.terncode.feature.thread.view.AudioMarks
import dev.terncode.feature.thread.view.VideoMarks
import kotlin.math.roundToInt

/**
 * `![](src)` in a message, as T3's `ThreadMarkdownImage` shows it: the place it takes is drawn at once, the picture
 * comes into it once it is loaded, "Image unavailable" when it does not come, and a tap opens it among the pictures of
 * its message; a long press offers to save, copy or share it (T3 `MediaActionsMenu`). The place keeps its height, so nothing moves when the picture arrives. One on the web comes through
 * the phone's guarded fetcher. One that is not loaded (a video, SVG) keeps its place, and a tap opens what it names.
 */
@Composable
internal fun PictureItem(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? PictureBlock
    val mark = remember(model.source, b?.target?.href) { b?.let { model.source.pictureOf(it.target.href) } }
    Box(Modifier.fillMaxWidth().block(model, cell, gestures = actions)) {
        if (mark != null && AudioMarks.isAudio(mark)) {
            AudioRow(theme, model.source.pictures, mark) { actions.holdPicture(mark) }
        } else if (mark != null && VideoMarks.isVideo(mark)) {
            VideoFrame(theme, model.source.pictures, mark, b?.alt.orEmpty().ifEmpty { mark.name }, Modifier.inBox(cell), { actions.holdPicture(mark) }, actions::openVideo)
        } else if (mark != null) key(model.source, mark) {
            // A reused row must not keep the preceding picture while this one loads.
            Loaded(theme, model, cell, mark, b?.alt.orEmpty(), b?.target?.href.orEmpty(), { actions.holdPicture(mark) }) { actions.openFile(mark, galleryOf(model, cell)) }
        }
    }
}

@Composable
private fun Loaded(theme: Theme, model: ThreadModel, cell: BlockCell, mark: AttachmentMark, alt: String, href: String, hold: () -> Unit, open: () -> Unit) {
    val pictures = model.source.pictures
    // The picture is fitted into the height of its place, which is 9/16 of the line's width at most.
    val side = (paneWidth() * 9f / 16).roundToInt()
    var round by remember(mark) { mutableIntStateOf(0) }
    // T3 signs a file of the workspace anew when the agent may have changed it (workspaceMutationId).
    val revision = if (PictureMarks.sourceOf(mark).let { it is PictureSource.Media || it is PictureSource.Folder }) model.workspace else null
    val state by produceState<Shown>(pictures?.ready(mark, side)?.let(Shown::Here) ?: Shown.Coming, pictures, mark, side, round, revision) {
        if (revision != null && side > 0) value = pictures?.reload(mark, side, revision)?.let(Shown::Here) ?: (value as? Shown.Here ?: Shown.Gone)
        else if (value !is Shown.Here && side > 0) value = pictures?.load(mark, side)?.let(Shown::Here) ?: Shown.Gone
    }
    // Its size, for its place the next time the message is laid out.
    val density = LocalDensity.current.density
    (state as? Shown.Here)?.picture?.let { p ->
        LaunchedEffect(p, href, density) { PictureSizes.put(href, p.width / density, p.height / density) }
    }
    val label = alt.ifEmpty { mark.name }
    Box(
        Modifier.inBox(cell)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                role = Role.Image
            }
            .tap(theme, Press, label = "Open $label", onLongClick = if (state is Shown.Here) hold else null) { if (state is Shown.Gone) round++; open() },
        Alignment.Center,
    ) {
        when (val s = state) {
            is Shown.Here -> Image(
                s.picture, null,
                Modifier.fillMaxSize().clip(Shape).background(theme.bg.inset, Shape),
                contentScale = ContentScale.Fit,
            )
            // T3 says only that it is unavailable; the gallery offers to try again.
            Shown.Gone -> Text(
                "Image unavailable", Centred, theme.text.tertiary,
                Modifier.fillMaxSize().background(theme.bg.inset, Shape).padding(12.dp).wrapCentered(),
                maxLines = 2,
            )
            Shown.Coming -> Unit
        }
    }
}

private sealed interface Shown {
    class Here(val picture: ImageBitmap) : Shown
    data object Coming : Shown
    data object Gone : Shown
}

private val Shape = RoundedCornerShape(Radius.input)
private val Centred = Type.labelS.copy(textAlign = TextAlign.Center)
private val Press = PressLook(radius = Radius.input)

/** As large as the picture's place in the drawn block, and there. */
private fun Modifier.inBox(cell: BlockCell): Modifier = layout { measurable, constraints ->
    val box = (cell.drawn() as? PictureDrawn)?.box
    val w = box?.width?.roundToInt()?.coerceAtMost(constraints.maxWidth) ?: 0
    val h = box?.height?.roundToInt() ?: 0
    val p = measurable.measure(Constraints.fixed(w, h))
    layout(constraints.maxWidth, constraints.maxHeight.takeIf { it != Constraints.Infinity } ?: h) {
        p.place(box?.left?.roundToInt() ?: 0, box?.top?.roundToInt() ?: 0)
    }
}

private fun Modifier.wrapCentered(): Modifier = this then Modifier.layout { measurable, constraints ->
    val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
    layout(constraints.maxWidth, constraints.maxHeight) { p.place((constraints.maxWidth - p.width) / 2, (constraints.maxHeight - p.height) / 2) }
}

/** The pictures of the message, as T3's `messageImageGallery`: its attachments first, then those written in it. */
internal fun galleryOf(model: ThreadModel, cell: BlockCell): List<AttachmentMark> {
    val blocks = model.entryOf(cell.key)?.blocks ?: return emptyList()
    val files = blocks.filterIsInstance<AttachmentsBlock>().flatMap { b -> b.files.filter { it.image } }
    val written = blocks.filterIsInstance<PictureBlock>().mapNotNull { model.source.pictureOf(it.target.href) }.filter { it.image }
    return files + written
}
