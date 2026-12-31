// The controls of a playing video follow T3 Code apps/mobile/src/components/MediaVideoPlayer.tsx at 2fe9f932 (MIT, see
// NOTICE): the platform's controls there (play, pause, seek, full screen), "Video unavailable" with Retry, a spinner while
// it loads.
package dev.terncode.feature.thread.ui

import android.view.TextureView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.delay

/** [player] drawn, contained in the place, with its controls; it pauses when the screen goes. [full]: to full screen, from where it stands. [stay]: the controls do, as there is nothing else to see. */
@Composable
internal fun VideoSurface(theme: Theme, player: VideoPlayer, modifier: Modifier, full: ((Int) -> Unit)?, stay: Boolean = false, retry: () -> Unit) {
    val life = LocalLifecycleOwner.current
    DisposableEffect(player, life) {
        val watcher = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) player.pause() }
        life.lifecycle.addObserver(watcher)
        onDispose { life.lifecycle.removeObserver(watcher) }
    }
    LaunchedEffect(player, player.playing) {
        while (player.playing) {
            player.tick()
            delay(TICK_MS)
        }
    }
    var controls by remember(player) { mutableStateOf(true) }
    LaunchedEffect(controls, player.playing) {
        if (controls && player.playing && !stay) {
            delay(HIDE_MS)
            controls = false
        }
    }
    // While they are hidden a screen reader has nothing else to press.
    val said = if (controls) Modifier else Modifier.semantics {
        contentDescription = "Video"
        onClick("Show the controls") { true.also { controls = true } }
    }
    Box(modifier.background(Color.Black).pointerInput(player) { detectTapGestures { controls = stay || !controls } }.then(said), Alignment.Center) {
        val ratio = if (player.width > 0 && player.height > 0) player.width.toFloat() / player.height else 16f / 9f
        AndroidView({ TextureView(it).apply { surfaceTextureListener = player } }, Modifier.aspectRatio(ratio))
        when (player.state) {
            VideoPlayer.State.Failed -> Unavailable(theme, player.why, retry)
            VideoPlayer.State.Loading -> Spinner()
            VideoPlayer.State.Ready -> {
                if (controls || !player.playing) Controls(theme, player, full)
                else if (player.isShort) Spinner()
            }
        }
    }
}

@Composable
private fun Controls(theme: Theme, player: VideoPlayer, full: ((Int) -> Unit)?) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f))) {
        val label = if (player.playing) "Pause video" else "Play video"
        if (player.playing && player.isShort) Box(Modifier.align(Alignment.Center)) { Spinner(side = 60.dp) }
        Box(
            Modifier.align(Alignment.Center).size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f))
                .tap(theme, PressLook.IconButton, label = label) { if (player.playing) player.pause() else player.play() },
            Alignment.Center,
        ) { PlayGlyph(pause = player.playing) }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(start = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Text("${clock(player.position)} / ${clock(player.duration)}", Type.labelS, Color.White, maxLines = 1)
            SeekBar(player, Modifier.weight(1f).height(32.dp))
            if (full != null) IconButton(theme, Icons.Expand, "Full screen", size = 18.dp, color = Color.White) { full(player.position) }
            else Box(Modifier.size(10.dp))
        }
    }
}

@Composable
private fun SeekBar(player: VideoPlayer, modifier: Modifier) {
    fun to(x: Float, width: Int) = if (width > 0) player.seek((x / width * player.duration).toInt()) else Unit
    Canvas(
        modifier.semantics { contentDescription = "Seek" }
            .pointerInput(player) { detectTapGestures { to(it.x, size.width) } }
            .pointerInput(player) { detectHorizontalDragGestures { change, _ -> to(change.position.x, size.width) } },
    ) {
        val y = size.height / 2
        val done = if (player.duration > 0) player.position.toFloat() / player.duration else 0f
        val h = 3.dp.toPx()
        drawRect(Color.White.copy(alpha = 0.35f), Offset(0f, y - h / 2), Size(size.width, h))
        drawRect(Color.White, Offset(0f, y - h / 2), Size(size.width * done.coerceIn(0f, 1f), h))
        drawCircle(Color.White, 6.dp.toPx(), Offset(size.width * done.coerceIn(0f, 1f), y))
    }
}

/** A triangle to play, two bars to pause. */
@Composable
internal fun PlayGlyph(pause: Boolean = false, color: Color = Color.White, side: androidx.compose.ui.unit.Dp = 20.dp) {
    Canvas(Modifier.size(side)) {
        if (pause) {
            val w = size.width * 0.28f
            drawRect(color, Offset(size.width * 0.14f, 0f), Size(w, size.height))
            drawRect(color, Offset(size.width * 0.58f, 0f), Size(w, size.height))
        } else {
            val path = Path().apply {
                moveTo(size.width * 0.2f, 0f)
                lineTo(size.width, size.height / 2)
                lineTo(size.width * 0.2f, size.height)
                close()
            }
            drawPath(path, color)
        }
    }
}

@Composable
internal fun Spinner(color: Color = Color.White, side: androidx.compose.ui.unit.Dp = 28.dp, spoken: String = "Loading video") {
    val turn by rememberInfiniteTransition(label = "loading").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Restart), label = "turn")
    Canvas(Modifier.size(side).semantics { contentDescription = spoken }) {
        drawArc(color, turn, 270f, false, style = Stroke((side.toPx() / 9f).coerceAtLeast(2.dp.toPx())))
    }
}

/** T3's "Video unavailable", why, and a way to try again. */
@Composable
internal fun Unavailable(theme: Theme, why: String, retry: () -> Unit) {
    Column(Modifier.fillMaxSize().background(Color.Black).padding(12.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("Video unavailable", Type.labelS, Color.White.copy(alpha = 0.8f), maxLines = 2)
        if (why.isNotEmpty()) Text(why, Type.labelS, Color.White.copy(alpha = 0.6f), Modifier.padding(top = 4.dp), maxLines = 3)
        Text("Retry", Type.labelM, Color.White, Modifier.tap(theme, PressLook.IconButton, label = "Retry video", onClick = retry).padding(12.dp), maxLines = 1)
    }
}

private fun clock(ms: Int): String {
    val s = ms.coerceAtLeast(0) / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

private const val TICK_MS = 250L
private const val HIDE_MS = 2500L
