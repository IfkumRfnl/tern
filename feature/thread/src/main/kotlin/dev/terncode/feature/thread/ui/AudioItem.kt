// The player follows T3 Code apps/mobile/src/features/threads/ThreadInlineFilePreview.tsx (Play/Pause/Retry audio) at
// 678a906e, that a recording is shown as a voice message with its length VoiceMessage of bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import dev.terncode.design.icons.Icon
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.edge
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.feature.thread.view.StreamSource
import dev.terncode.feature.thread.view.VideoStream
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** `recording-<when>-<length>ms.m4a` or `recording-<when>.wav`: somebody spoke. */
private val VOICE = Regex("recording-\\d{13}(?:-(\\d{1,9})ms\\.m4a|\\.wav)")

private enum class AudioStep { Idle, Fetching, Playing, Paused, Failed }

/**
 * Play, Pause or Retry, the name and how long it is. It is played as it comes, from the first tap on; the player goes with the row.
 * Somebody else's sound pauses it, and it pauses what is read aloud.
 */
@Composable
internal fun AudioRow(theme: Theme, pictures: Pictures?, audio: AttachmentMark, hold: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var step by remember(audio) { mutableStateOf(AudioStep.Idle) }
    val player = remember(audio) { arrayOfNulls<MediaPlayer>(1) }
    val bytes = remember(audio) { arrayOfNulls<VideoStream.Bytes>(1) }
    val voice = remember(audio) { VOICE.matchEntire(audio.name) }
    var length by remember(audio) { mutableIntStateOf(voice?.groupValues?.get(1)?.toIntOrNull() ?: 0) }
    var at by remember(audio) { mutableIntStateOf(0) }
    val sound = LocalContext.current.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    val focus = remember(audio) {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener { if (it < 0 && player[0]?.isPlaying == true) { player[0]?.pause(); step = AudioStep.Paused } }.build()
    }
    fun rest(next: AudioStep) {
        step = next
        sound?.abandonAudioFocusRequest(focus)
    }
    fun release() {
        // First what the player waits for, else its end waits too.
        bytes[0]?.close()
        bytes[0] = null
        player[0]?.release()
        player[0] = null
    }
    fun fail() {
        release()
        rest(AudioStep.Failed)
    }
    DisposableEffect(audio) {
        onDispose {
            release()
            sound?.abandonAudioFocusRequest(focus)
        }
    }
    LaunchedEffect(step) {
        while (step == AudioStep.Playing) {
            at = player[0]?.currentPosition ?: 0
            delay(TICK_MS)
        }
    }
    fun start(file: File?, stream: VideoStream?) {
        try {
            val p = MediaPlayer().also { player[0] = it }
            if (file != null) p.setDataSource(file.path) else p.setDataSource(StreamSource(checkNotNull(stream).open().also { bytes[0] = it }))
            // To the player a line that is lost is the end of the sound.
            p.setOnCompletionListener { if (bytes[0]?.trouble != null) fail() else { at = 0; rest(AudioStep.Paused) } }
            p.setOnErrorListener { _, _, _ -> fail(); true }
            p.setOnPreparedListener {
                length = it.duration
                sound?.requestAudioFocus(focus)
                it.start()
                step = AudioStep.Playing
            }
            p.prepareAsync()
        } catch (_: Exception) {
            fail()
        }
    }
    val press: () -> Unit = {
        when (step) {
            AudioStep.Playing -> { player[0]?.pause(); rest(AudioStep.Paused) }
            AudioStep.Fetching -> Unit
            AudioStep.Paused -> player[0]?.let { sound?.requestAudioFocus(focus); it.start(); step = AudioStep.Playing }
            AudioStep.Idle, AudioStep.Failed -> {
                step = AudioStep.Fetching
                scope.launch { start(pictures?.video(audio), pictures?.stream(audio)) }
            }
        }
    }
    val name = if (voice != null) "Voice message" else audio.name
    val label = when (step) { AudioStep.Playing -> "Pause audio"; AudioStep.Failed -> "Retry audio"; else -> "Play audio" }
    Row(
        Modifier.widthIn(max = 320.dp).surface(theme.bg.raised, theme.edge, Radius.input)
            .tap(theme, label = "$name, $label", onLongClick = hold, onClick = press)
            .defaultMinSize(minHeight = 48.dp).padding(end = 12.dp),
        Arrangement.spacedBy(4.dp),
        Alignment.CenterVertically,
    ) {
        Box(Modifier.padding(8.dp).size(32.dp).clip(CircleShape).background(theme.text.primary), Alignment.Center) {
            when (step) {
                AudioStep.Failed -> Icon(Icons.Refresh, theme.bg.base, size = 16.dp)
                AudioStep.Fetching -> Spinner(theme.bg.base, 16.dp, "Loading audio")
                else -> PlayGlyph(pause = step == AudioStep.Playing, color = theme.bg.base, side = 12.dp)
            }
        }
        Column {
            Text(name, Type.labelL, theme.text.primary, maxLines = 1)
            Text(if (step == AudioStep.Failed) "Audio unavailable" else if (step == AudioStep.Fetching) "Loading" else if (length <= 0) "Audio" else if (at > 0) "${clock(at)} / ${clock(length)}" else clock(length), Type.labelS, theme.text.secondary, maxLines = 1)
        }
    }
}

private const val TICK_MS = 250L

private fun clock(millis: Int) = ((millis + 500) / 1000).let { "%d:%02d".format(it / 60, it % 60) }
