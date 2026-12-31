// A video in a message follows T3 Code apps/mobile/src/features/threads/ThreadMarkdownVideo.tsx,
// apps/mobile/src/components/MediaVideoPlayer.tsx (MediaVideoPlayerContent), VideoThumbnailImage.tsx and
// apps/mobile/src/components/ui/VideoPreviewModal.android.tsx at 2fe9f932 (MIT, see NOTICE): its first frame in a 16:9
// frame at most 480 wide with a play button and its name, played in its place on a tap, full screen from there with
// Save video and Share; a long press offers what can be done with it.
package dev.terncode.feature.thread.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.feature.thread.view.VideoStream
import java.io.File
import kotlinx.coroutines.launch

private sealed interface Step {
    data object Poster : Step
    data object Fetching : Step
    data object Gone : Step
    class Playing(val video: PlayedVideo) : Step
}

/**
 * [video] in its frame ([modifier] gives the size). No player is made before a tap, and the one made is released when
 * the frame leaves the screen. [at]: played at once from there, as the full screen does. [full]: to full screen.
 */
@Composable
internal fun VideoFrame(
    theme: Theme,
    pictures: Pictures?,
    video: AttachmentMark,
    label: String,
    modifier: Modifier,
    hold: (() -> Unit)? = null,
    full: ((AttachmentMark, Int) -> Unit)? = null,
    at: Int? = null,
) {
    val scope = rememberCoroutineScope()
    var step by remember(video) { mutableStateOf<Step>(if (at != null) Step.Fetching else Step.Poster) }
    fun fetch() {
        step = Step.Fetching
        scope.launch { step = playable(pictures, video) }
    }
    if (at != null) LaunchedEffect(video) { step = playable(pictures, video) }
    Box(modifier.clip(FrameShape).background(Color.Black), Alignment.Center) {
        when (val s = step) {
            is Step.Playing -> Played(theme, s.video, at ?: 0, full?.let { f -> { from: Int -> f(video, from) } })
            else -> Poster(theme, pictures, video, label, s, hold) { if (s != Step.Fetching) fetch() }
        }
    }
}

/** Its copy on the phone, or else as it comes. */
private suspend fun playable(pictures: Pictures?, video: AttachmentMark): Step =
    (pictures?.video(video)?.let(PlayedVideo::Kept) ?: pictures?.stream(video)?.let(PlayedVideo::Coming))?.let(Step::Playing) ?: Step.Gone

@Composable
private fun Played(theme: Theme, video: PlayedVideo, at: Int, full: ((Int) -> Unit)?, modifier: Modifier = Modifier.fillMaxSize(), begins: Boolean = true, isSound: Boolean = false) {
    val context = LocalContext.current
    // Where it broke off, for the next attempt.
    var from by remember(video) { mutableIntStateOf(at) }
    var attempt by remember(video) { mutableIntStateOf(0) }
    val player = remember(video, attempt) { VideoPlayer(context, video, from, wants = begins || attempt > 0) }
    DisposableEffect(player) { onDispose { player.release() } }
    VideoSurface(theme, player, modifier, full?.let { f -> { at: Int -> player.pause(); f(at) } }, stay = isSound) {
        from = player.position
        attempt++
    }
}

/** A video or a sound that is all there is on its page (T3 WorkspaceFileVideoPreview): its [file] on the phone, or as it comes. It waits to be played. */
@Composable
fun MediaPlace(theme: Theme, file: File?, stream: VideoStream?, isSound: Boolean, modifier: Modifier) {
    val video = remember(file, stream) { file?.let(PlayedVideo::Kept) ?: stream?.let(PlayedVideo::Coming) } ?: return
    // The black goes on under the navigation bar, the controls stand above it.
    Played(theme, video, 0, null, modifier.background(Color.Black).windowInsetsPadding(WindowInsets.navigationBars), begins = false, isSound)
}

/** The first frame, when it is there, behind the play button and the name; "Video unavailable" when it did not come. */
@Composable
private fun Poster(theme: Theme, pictures: Pictures?, video: AttachmentMark, label: String, step: Step, hold: (() -> Unit)?, play: () -> Unit) {
    val poster by produceState(pictures?.poster(video), pictures, video) { if (value == null) value = pictures?.loadPoster(video) }
    Box(Modifier.fillMaxSize().tap(theme, FramePress, label = "Play $label", onLongClick = hold, onClick = play), Alignment.Center) {
        poster?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        when (step) {
            Step.Gone -> Text("Video unavailable", Type.labelS, Color.White.copy(alpha = 0.8f), Modifier.padding(12.dp), maxLines = 2)
            Step.Fetching -> Spinner()
            else -> Box(Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)), Alignment.Center) { PlayGlyph() }
        }
        if (step != Step.Gone) {
            Text(
                label, Type.labelS, Color.White,
                Modifier.align(Alignment.BottomEnd).padding(start = 56.dp, end = 8.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(4.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 8.dp, vertical = 4.dp),
                maxLines = 1,
            )
        }
    }
}

/** T3's video preview: the video played at once from [at], its name above, Save video and Share below. */
@Composable
internal fun VideoPage(
    theme: Theme,
    pictures: Pictures?,
    video: AttachmentMark,
    at: Int,
    act: (AttachmentMark, PictureAct) -> Unit,
    bar: @Composable (title: String) -> Unit,
) {
    Column(Modifier.fillMaxSize()) {
        bar(video.name)
        VideoFrame(theme, pictures, video, video.name, Modifier.weight(1f).fillMaxWidth(), at = at)
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 16.dp, vertical = 12.dp),
            Arrangement.spacedBy(12.dp),
        ) {
            Button(theme, "Save video", Modifier.weight(1f), icon = Icons.ArrowDown) { act(video, PictureAct.Save) }
            Button(theme, "Share", Modifier.weight(1f), icon = Icons.ShareNodes) { act(video, PictureAct.Share) }
        }
    }
}

private val FrameShape = RoundedCornerShape(Radius.input)
private val FramePress = PressLook(radius = Radius.input)
