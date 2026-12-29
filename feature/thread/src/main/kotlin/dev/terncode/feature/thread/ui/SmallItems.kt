package dev.terncode.feature.thread.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.design.tokens.hairline
import dev.terncode.feature.thread.ThreadModel
import dev.terncode.feature.thread.model.AttachmentsBlock
import dev.terncode.feature.thread.model.MoreBlock
import dev.terncode.feature.thread.model.StatusBlock
import dev.terncode.feature.thread.model.UnsupportedBlock
import dev.terncode.feature.thread.text.CardFrame
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.PictureSource
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.feature.thread.view.SendMark
import dev.terncode.feature.thread.view.SendTone
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.AudioMarks
import dev.terncode.feature.thread.view.VideoMarks
import dev.terncode.feature.thread.view.await
import kotlinx.coroutines.currentCoroutineContext

/** `.pulse`: a step that goes on. Still where the system asks for no motion. */
@Composable
internal fun Pulse(theme: Theme, modifier: Modifier) {
    val alpha = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        if (currentCoroutineContext()[MotionDurationScale]?.scaleFactor == 0f) return@LaunchedEffect
        alpha.animateTo(0.3f, infiniteRepeatable(tween(1000), RepeatMode.Reverse))
    }
    val color = theme.accent.base
    Spacer(modifier.size(8.dp).drawBehind { drawCircle(color, alpha = alpha.value) })
}

/** `.uatt`: in the card of the message. The size of a picture is known before it is there. */
@Composable
internal fun Attachments(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? AttachmentsBlock ?: return
    Row(
        Modifier.fillMaxWidth()
            .drawBehind {
                val top = if (b.card.first) b.top.dp.toPx() else 0f
                val bottom = size.height
                cell.look?.let { CardFrame(b.card, top, bottom).draw(this, it) }
            }
            .padding(start = bubbleLeft(cell), top = b.top.dp + if (b.card.first) 16.dp else 0.dp, end = Space.gutter, bottom = if (b.card.last) 20.dp else 8.dp)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        for (file in b.files) {
            // T3 plays a video attachment in its place, 224 wide.
            if (AudioMarks.isAudio(file)) AudioRow(theme, model.source.pictures, file) { actions.holdPicture(file) }
            else if (VideoMarks.isVideo(file)) VideoFrame(theme, model.source.pictures, file, file.name, Modifier.width(224.dp).aspectRatio(16f / 9f), { actions.holdPicture(file) }, actions::openVideo)
            else Attachment(theme, model.source.pictures, file, model.workspace) { actions.openFile(file, b.files) }
        }
    }
}

/** Where the user's card begins at the left. */
@Composable
internal fun bubbleLeft(cell: BlockCell): Dp = cell.look?.let { with(LocalDensity.current) { it.bubbleLeft.toDp() } } ?: Space.gutter

private val MorePress = PressLook(radius = Radius.input)

/** At the end of a long message of the user, in its card. */
@Composable
internal fun More(theme: Theme, model: ThreadModel, cell: BlockCell) {
    val b = cell.block as? MoreBlock ?: return
    Box(
        Modifier.fillMaxWidth()
            .drawBehind { cell.look?.let { CardFrame(b.card, 0f, size.height).draw(this, it) } }
            .padding(start = bubbleLeft(cell), end = Space.gutter, bottom = 4.dp),
    ) {
        Text(
            if (b.open) "Show less" else "Show full message", Type.labelM, theme.accent.text,
            Modifier.fillMaxWidth().height(44.dp).tap(theme, MorePress) { model.toggleWhole(cell.key) }.padding(horizontal = 16.dp).wrapContentHeight(Alignment.CenterVertically),
            maxLines = 1,
        )
    }
}

private val TileShape = RoundedCornerShape(Radius.input)
private val TilePress = PressLook(radius = Radius.input)

@Composable
internal fun Attachment(theme: Theme, pictures: Pictures?, file: AttachmentMark, workspace: String? = null, onClick: () -> Unit) {
    val tile = Modifier
        .tap(theme, TilePress, label = "Open", onClick = onClick)
        .surface(theme.bg.inset, theme.stroke.subtle, Radius.input)
        .semantics { contentDescription = file.name }
    if (file.image) {
        val side = with(LocalDensity.current) { 64.dp.roundToPx() }
        // A file of the workspace is fetched again when the agent may have changed it, as [Loaded] does.
        val revision = workspace?.takeIf { PictureMarks.sourceOf(file).let { it is PictureSource.Media || it is PictureSource.Folder } }
        val seen by produceState(pictures?.ready(file, side), pictures, file, side, revision) {
            if (revision != null) value = pictures?.reload(file, side, revision) ?: value
            else if (value == null) value = pictures?.await(file, side)
        }
        Box(tile.size(64.dp).clip(TileShape), Alignment.Center) {
            val picture = seen
            if (picture == null) Icon(Icons.Image, theme.text.tertiary, size = 20.dp)
            else Image(picture, null, Modifier.size(64.dp), contentScale = ContentScale.Crop)
        }
        return
    }
    Row(tile.height(64.dp).widthIn(max = 200.dp).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Icon(Icons.File, theme.text.secondary, size = 18.dp)
        Text(file.name, Type.labelM, theme.text.primary, maxLines = 1)
    }
}

/** `.sline` and `.sfail`: the words are those of the composer's rules. */
@Composable
internal fun Status(theme: Theme, model: ThreadModel, cell: BlockCell, actions: ItemActions) {
    val b = cell.block as? StatusBlock ?: return
    val line = b.message.line ?: return
    val buttons = line.retry != null || line.edit || line.discard != null
    val ink = when (line.tone) {
        SendTone.Quiet -> theme.text.tertiary
        SendTone.Warning -> theme.status.warning
        SendTone.Bad -> theme.status.dangerText
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Space.gutter).defaultMinSize(minHeight = if (buttons) 48.dp else 28.dp)
            .padding(start = 16.dp, top = 2.dp, end = if (buttons) 4.dp else 16.dp),
        if (buttons) Arrangement.Start else Arrangement.End,
        Alignment.CenterVertically,
    ) {
        Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
            when (line.mark) {
                SendMark.Sent -> Icon(Icons.Check, ink, size = 14.dp)
                SendMark.Retrying -> Icon(Icons.Refresh, ink, size = 14.dp)
                SendMark.Failed -> Icon(Icons.Warning, ink, size = 14.dp)
                null -> Unit
            }
            Text(line.text, Type.labelS, ink, maxLines = 1)
        }
        if (buttons) Spacer(Modifier.weight(1f))
        if (line.edit) TextButton(theme, "Edit") { model.send(ThreadAction.TakeBack(b.message.id)) }
        line.retry?.let { TextButton(theme, it) { model.send(ThreadAction.RetrySend(b.message.id)) } }
        line.discard?.let { warning -> Discard(theme, warning, b.message.id, actions) }
    }
}

private val ButtonPress = PressLook(radius = Radius.input)

/** `.tbtn` */
@Composable
private fun TextButton(theme: Theme, text: String, onClick: () -> Unit) {
    Box(
        Modifier.tap(theme, ButtonPress, onClick = onClick).defaultMinSize(48.dp, 48.dp).padding(horizontal = 12.dp),
        Alignment.Center,
    ) { Text(text, Type.labelL, theme.accent.text, maxLines = 1) }
}

/** Asks before it drops what may have arrived. */
@Composable
private fun Discard(theme: Theme, warning: String, messageId: String, actions: ItemActions) {
    val at = remember { Anchor() }
    Box(Modifier.anchor(at)) { TextButton(theme, "Discard") { actions.discard(messageId, warning, at) } }
}

/** `.uns`: neutral, so that a newer machine never breaks a thread. */
@Composable
internal fun Unsupported(theme: Theme, cell: BlockCell) {
    val b = cell.block as? UnsupportedBlock ?: return
    val edge = theme.stroke.strong
    Row(
        Modifier.padding(start = Space.gutter, top = b.top.dp, end = Space.gutter).fillMaxWidth()
            .drawBehind {
                val w = hairline()
                val dash = PathEffect.dashPathEffect(floatArrayOf(3 * w, 2 * w))
                drawRoundRect(edge, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), CornerRadius(Radius.input.toPx()), Stroke(w, pathEffect = dash))
            }
            .semantics(mergeDescendants = true) { }
            .padding(horizontal = 15.dp, vertical = 11.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Icon(Icons.Box, theme.text.secondary, size = 18.dp)
        Column(Modifier.weight(1f)) {
            Text("Unsupported item", Type.labelM, theme.text.secondary)
            if (b.name.isNotEmpty()) Text(b.name, Type.codeS, theme.text.tertiary, maxLines = 2)
        }
    }
}
