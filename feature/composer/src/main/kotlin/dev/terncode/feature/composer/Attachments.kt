package dev.terncode.feature.composer

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import android.graphics.ImageDecoder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** `.atts`: what will be sent with the message. */
@Composable
internal fun AttachmentRow(theme: Theme, all: List<Attachment>, onRemove: (String) -> Unit, onRetry: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 15.dp, top = 13.dp, end = 15.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        for (a in all) key(a.id) { AttachmentTile(theme, a, { onRemove(a.id) }) { onRetry(a.id) } }
    }
}

private val TileShape = RoundedCornerShape(Radius.input)

@Composable
private fun AttachmentTile(theme: Theme, a: Attachment, onRemove: () -> Unit, onRetry: () -> Unit) {
    Box(
        Modifier
            .clip(TileShape)
            .surface(if (a.kind == AttachmentKind.Image) theme.marks.avatar[a.tint % theme.marks.avatar.size].fill else Color.Transparent, theme.stroke.subtle, Radius.input)
            .then(if (a.problem == null) Modifier else Modifier.tap(theme, onClick = onRetry))
            .height(64.dp),
    ) {
        if (a.problem != null) {
            Row(
                Modifier.widthIn(max = 200.dp).height(64.dp).padding(start = 13.dp, end = 41.dp).semantics { contentDescription = "${a.name}: ${a.problem}. Try again" },
                Arrangement.spacedBy(8.dp),
                Alignment.CenterVertically,
            ) {
                Icon(Icons.Refresh, theme.status.dangerText, size = 18.dp)
                Column {
                    Text(a.name, Type.labelM, theme.text.primary, maxLines = 1)
                    Text(a.problem, Type.labelS, theme.status.dangerText, maxLines = 1)
                }
            }
        } else if (a.kind == AttachmentKind.Image) {
            Picture(theme, a)
        } else {
            Row(
                Modifier.widthIn(max = 200.dp).height(64.dp).padding(start = 13.dp, end = 41.dp),
                Arrangement.spacedBy(8.dp),
                Alignment.CenterVertically,
            ) {
                val voice = VoiceNames.shown(a)
                Icon(if (voice == null) Icons.File else Icons.Mic, theme.text.primary, size = 18.dp)
                Text(voice ?: a.name, Type.labelM, theme.text.primary, maxLines = 1)
            }
        }
        Remove(theme, a, Modifier.align(Alignment.TopEnd), onRemove)
        // Waiting for the line looks like being under way: it goes up by itself, and Send does not wait for it.
        if (a.uploading || a.remoteId == null && a.problem == null) Uploading(theme, a.progress, Modifier.align(Alignment.BottomStart).matchParentSize())
    }
}

private val RemovePress = PressLook(radius = 12.dp, inset = 4.dp)

@Composable
private fun Remove(theme: Theme, a: Attachment, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .tap(theme, RemovePress, onClick = onClick)
            .semantics { contentDescription = "Remove ${a.name}" }
            .size(32.dp)
            .padding(4.dp)
            .surface(theme.bg.overlay, theme.stroke.strong, 12.dp),
        Alignment.Center,
    ) { Icon(Icons.Close, theme.text.primary, size = 14.dp) }
}

/** The picture itself, as soon as it is read; until then a sign of one. */
@Composable
private fun Picture(theme: Theme, a: Attachment) {
    val side = with(LocalDensity.current) { 64.dp.roundToPx() }
    val seen by produceState<ImageBitmap?>(null, a.path, side) { value = a.path?.let { withContext(Dispatchers.IO) { thumbnail(it, side) } } }
    Box(Modifier.size(64.dp).semantics { contentDescription = a.name }, Alignment.Center) {
        val picture = seen
        if (picture == null) Icon(Icons.Image, theme.marks.avatar[a.tint % theme.marks.avatar.size].letter, size = 28.dp)
        else Image(picture, null, Modifier.size(64.dp), contentScale = ContentScale.Crop)
    }
}

/** Not larger than needed. Null for what is no picture. */
private fun thumbnail(path: String, side: Int): ImageBitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(File(path))) { decoder, info, _ ->
        val scale = side.toFloat() / minOf(info.size.width, info.size.height)
        if (scale < 1) decoder.setTargetSize(maxOf(1, (info.size.width * scale).toInt()), maxOf(1, (info.size.height * scale).toInt()))
    }.asImageBitmap()
} catch (_: Exception) {
    null
} catch (_: OutOfMemoryError) {
    null
}

/** `.upl`: 3 dp along the bottom, drawn only. */
@Composable
private fun Uploading(theme: Theme, progress: Int, modifier: Modifier) {
    val done = remember { Animatable(0f) }
    LaunchedEffect(progress) { done.animateTo(progress / 100f, tween(STEP_MS, easing = LinearEasing)) }
    Spacer(
        modifier.drawBehind {
            val h = 3.dp.toPx()
            val top = Offset(0f, size.height - h)
            drawRect(theme.stroke.strong, top, Size(size.width, h))
            drawRect(theme.accent.base, top, Size(size.width * done.value, h))
        },
    )
}

private const val STEP_MS = 150
