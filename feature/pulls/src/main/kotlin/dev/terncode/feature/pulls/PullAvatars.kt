package dev.terncode.feature.pulls

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.terncode.calls.at
import dev.terncode.calls.text
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Pictures of people from the forge, by their address; the host decides which addresses it fetches. */
interface PullAvatars {
    /** Main thread, at once: what is in memory. */
    fun ready(url: String, side: Int): ImageBitmap?

    /** Null: it is not fetched, or it did not come. */
    suspend fun load(url: String, side: Int): ImageBitmap?
}

/** The author's picture, as the forge gives it. */
internal val Pull.avatar: String get() = json.at("author").text("avatarUrl").orEmpty()

/**
 * T3's `PullRequestAvatar`: the person's picture in a circle, or the first letter of their login while there is none.
 * The name stands beside it, so it says nothing to a screen reader.
 */
@Composable
internal fun PullAvatar(theme: Theme, avatars: PullAvatars?, login: String, url: String, size: Dp = 20.dp) {
    val side = with(LocalDensity.current) { size.roundToPx() }
    val picture by produceState(if (url.isEmpty()) null else avatars?.ready(url, side), avatars, url, side) {
        if (value == null && url.isNotEmpty()) value = avatars?.load(url, side)
    }
    val shown = picture
    Box(Modifier.size(size).clip(CircleShape).clearAndSetSemantics { }, Alignment.Center) {
        if (shown != null) Image(shown, null, Modifier.size(size), contentScale = ContentScale.Crop)
        else Box(Modifier.size(size).surface(theme.bg.inset, theme.stroke.subtle, size / 2), Alignment.Center) {
            Text(login.firstOrNull()?.uppercase() ?: "?", Type.labelS.copy(fontSize = (size.value * 0.45f).sp), theme.text.secondary, maxLines = 1)
        }
    }
}
