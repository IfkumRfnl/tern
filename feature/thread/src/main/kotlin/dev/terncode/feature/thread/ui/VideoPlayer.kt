// Playing a video of a message follows T3 Code apps/mobile/src/components/MediaVideoPlayer.tsx (LoadedMediaVideo) and
// apps/mobile/src/lib/useMediaVideoPlayback.ts at 2fe9f932 (MIT, see NOTICE): one player per shown video, made only when
// it is played, paused when the screen goes, given up with its place; the shared audio is asked for while it plays.
package dev.terncode.feature.thread.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.SystemClock
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.feature.thread.view.StreamSource
import dev.terncode.feature.thread.view.VideoStream
import java.io.File
import java.io.IOException

/** What is played: a copy on the phone, or a [VideoStream]. */
internal sealed interface PlayedVideo {
    class Kept(val file: File) : PlayedVideo
    class Coming(val stream: VideoStream) : PlayedVideo
}

/** The platform's player of one video, drawn into a [TextureView] (it scrolls with the list). [wants]: it begins by itself. Main thread only. */
@Stable
internal class VideoPlayer(context: Context, video: PlayedVideo, private val startAt: Int, private var wants: Boolean = true) : TextureView.SurfaceTextureListener {
    enum class State { Loading, Ready, Failed }

    var state by mutableStateOf(State.Loading)
        private set
    var playing by mutableStateOf(false)
        private set

    /** It plays, and what comes next is not here yet. */
    var isShort by mutableStateOf(false)
        private set

    /** Why it is [State.Failed], for the user. */
    var why = ""
        private set
    var duration by mutableIntStateOf(0)
        private set
    var position by mutableIntStateOf(startAt)
        private set
    var width by mutableIntStateOf(0)
        private set
    var height by mutableIntStateOf(0)
        private set

    private var player: MediaPlayer? = MediaPlayer()
    private var surface: Surface? = null
    private var bytes: VideoStream.Bytes? = null
    private var isPrepared = false

    /** When it last moved on, in milliseconds of the phone's running time. */
    private var movedAt = 0L
    private val audio = context.getSystemService(AudioManager::class.java)
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(ATTRIBUTES)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }
        .build()

    init {
        val p = checkNotNull(player)
        p.setAudioAttributes(ATTRIBUTES)
        p.setOnPreparedListener {
            isPrepared = true
            duration = it.duration.coerceAtLeast(0)
            // One that does not begin by itself shows where it stands.
            if (startAt > 0 || !wants) it.seekTo(maxOf(startAt, 1))
            state = State.Ready
            if (wants) play()
        }
        p.setOnVideoSizeChangedListener { _, w, h ->
            width = w
            height = h
        }
        p.setOnCompletionListener {
            // To the player a line that is lost is the end of the video.
            if (bytes?.trouble != null) return@setOnCompletionListener fail()
            playing = false
            position = duration
            audio?.abandonAudioFocusRequest(focus)
        }
        p.setOnErrorListener { _, _, _ ->
            fail()
            true
        }
        try {
            when (video) {
                is PlayedVideo.Kept -> p.setDataSource(video.file.path)
                is PlayedVideo.Coming -> p.setDataSource(StreamSource(video.stream.open().also { bytes = it }))
            }
            p.prepareAsync()
        } catch (_: IOException) {
            fail()
        } catch (_: RuntimeException) {
            fail()
        }
    }

    fun play() {
        wants = true
        val p = player ?: return
        if (!isPrepared) return
        if (position >= duration && duration > 0) {
            position = 0
            p.seekTo(0)
        }
        audio?.requestAudioFocus(focus)
        p.start()
        movedAt = SystemClock.uptimeMillis()
        playing = true
    }

    fun pause() {
        wants = false
        val p = player
        if (p != null && isPrepared && p.isPlaying) p.pause()
        playing = false
        isShort = false
        audio?.abandonAudioFocusRequest(focus)
    }

    fun seek(to: Int) {
        val p = player ?: return
        if (!isPrepared) return
        position = to.coerceIn(0, duration)
        p.seekTo(position)
    }

    /** Where it stands, read while it plays. Android does not say that it waits when it reads from a [StreamSource]: it stands still. */
    fun tick() {
        val p = player ?: return
        if (!isPrepared) return
        val now = SystemClock.uptimeMillis()
        val at = p.currentPosition
        if (at != position) movedAt = now
        position = at
        isShort = now - movedAt > STILL_MS
    }

    fun release() {
        playing = false
        audio?.abandonAudioFocusRequest(focus)
        // First what the player waits for, else its end waits too.
        bytes?.close()
        bytes = null
        player?.release()
        player = null
        surface?.release()
        surface = null
    }

    private fun fail() {
        why = bytes?.trouble ?: "This phone cannot play it"
        state = State.Failed
        playing = false
        audio?.abandonAudioFocusRequest(focus)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface?.release()
        surface = Surface(texture).also { player?.setSurface(it) }
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        player?.setSurface(null)
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit

    private companion object {
        const val STILL_MS = 700L
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    }
}
