package dev.terncode.feature.camera

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** What the panel gives when it is over. */
sealed interface Shot {
    /** The file is the taker's now. */
    class Taken(val file: File, val isVideo: Boolean) : Shot
    data object Closed : Shot

    /** Nothing was ever shown: another camera app may still do. */
    data object NoCamera : Shot
    data object Failed : Shot
}

/** What filming tells. */
internal sealed interface Film {
    /** The first picture is in the file. */
    data object Runs : Film

    /** Always the last, and the file is closed. [isEmpty]: it was stopped before anything was in it. */
    class Ended(val ok: Boolean, val isEmpty: Boolean = false) : Film
}

/** The camera itself. Main thread, and answers there. */
internal interface Lens {
    fun photo(to: File, saved: (ok: Boolean) -> Unit)
    fun film(to: File, sound: Boolean, told: (Film) -> Unit)
    fun stop()

    /** A film was thrown away: ready for a photo again. */
    fun rest()

    /** Lets go of the camera and the microphone now; a film that runs still says that it ended. */
    fun release()
}

internal enum class Mic { Allowed, Unasked, Refused }

internal enum class Phase {
    Opening, Ready, Pressed, AskingMic, TakingPhoto, StartingFilm, Filming, Discarding, Saving, Over;

    val films get() = this == StartingFilm || this == Filming
}

/**
 * A touch of the shutter is a photo, holding it a video until it is let go. Whatever ends without a [Shot.Taken] leaves no
 * file. Main thread.
 *
 * After T3 Code (MIT): the states of apps/mobile/src/features/threads/ComposerCamera.tsx and of apps/mobile-nitro's
 * t3uikit/ComposerCamera.kt at 79b50ac5c. Not as T3: without the microphone a video has no sound; T3 closes the camera.
 */
@Stable
internal class Shooting(
    private val lens: Lens,
    private val scope: CoroutineScope,
    private val newFile: (isVideo: Boolean) -> File,
    private val delete: (File) -> Unit,
    private val done: (Shot) -> Unit,
    /** A finger that stays became a video. */
    private val held: () -> Unit = {},
) {
    var phase by mutableStateOf(Phase.Opening)
        private set
    var mic = Mic.Unasked
    var askMic: () -> Unit = {}
    private var file: File? = null
    private var timer: Job? = null

    init {
        limit()
    }

    private fun go(to: Phase) {
        timer?.cancel()
        phase = to
        when (to) {
            Phase.Pressed -> later(HOLD_MS) { hold() }
            Phase.TakingPhoto, Phase.StartingFilm, Phase.Discarding, Phase.Saving -> limit()
            else -> Unit
        }
    }

    private fun later(ms: Long, work: () -> Unit) {
        timer = scope.launch {
            delay(ms)
            work()
        }
    }

    /** CameraX can wait for ever without a word (T3 has the same limit). */
    private fun limit() = later(LIMIT_MS) { failed() }

    fun opened() {
        if (phase == Phase.Opening) go(Phase.Ready)
    }

    /** The other camera is being opened. */
    fun reopens() {
        if (phase != Phase.Ready) return
        go(Phase.Opening)
        limit()
    }

    fun press() {
        if (phase == Phase.Ready) go(Phase.Pressed)
    }

    /** The finger left the shutter, or was taken from it. */
    fun leave() {
        if (phase == Phase.Pressed) go(Phase.Ready)
    }

    /** The touch was taken away by the system: what was being filmed is not wanted. */
    fun lost() = if (phase.films) close() else leave()

    fun letGo() = when (phase) {
        Phase.Pressed -> shoot()
        Phase.StartingFilm -> end(Phase.Discarding)
        Phase.Filming -> end(Phase.Saving)
        else -> Unit
    }

    private fun end(to: Phase) {
        go(to)
        lens.stop()
    }

    fun shoot() {
        if (phase != Phase.Ready && phase != Phase.Pressed) return
        go(Phase.TakingPhoto)
        val to = newFile(false).also { file = it }
        lens.photo(to) { ok ->
            when {
                phase == Phase.Over -> delete(to)
                ok -> over(Shot.Taken(to, false))
                else -> failed()
            }
        }
    }

    fun hold() {
        if (phase != Phase.Ready && phase != Phase.Pressed) return
        // The phone's question takes the finger away: it is held again after the answer.
        if (mic == Mic.Unasked) {
            go(Phase.AskingMic)
            return askMic()
        }
        go(Phase.StartingFilm)
        held()
        val to = newFile(true).also { file = it }
        lens.film(to, mic == Mic.Allowed) { filmed(to, it) }
    }

    fun micAnswered(isAllowed: Boolean) {
        mic = if (isAllowed) Mic.Allowed else Mic.Refused
        if (phase == Phase.AskingMic) go(Phase.Ready)
    }

    private fun filmed(to: File, what: Film) {
        when {
            what is Film.Ended && phase == Phase.Over -> delete(to)
            what is Film.Ended && (phase == Phase.Discarding || phase == Phase.Saving && what.isEmpty) -> {
                delete(to)
                file = null
                go(Phase.Ready)
                lens.rest()
            }
            // Also at T3's limit of size, with the finger still down.
            what is Film.Ended && what.ok -> over(Shot.Taken(to, true))
            what is Film.Ended -> failed()
            phase == Phase.StartingFilm -> go(Phase.Filming)
        }
    }

    fun close() = over(Shot.Closed)

    fun failed() = over(if (phase == Phase.Opening) Shot.NoCamera else Shot.Failed)

    private fun over(shot: Shot) {
        if (phase == Phase.Over) return
        go(Phase.Over)
        lens.release()
        // One that is still being written goes when the camera says that it has ended.
        if (shot !is Shot.Taken) file?.let(delete)
        file = null
        done(shot)
    }

    private companion object {
        /** T3's. */
        const val HOLD_MS = 400L
        const val LIMIT_MS = 15_000L
    }
}
