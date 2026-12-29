package dev.terncode.live

import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.terncode.feature.composer.Dictated
import dev.terncode.feature.composer.Dictation
import dev.terncode.feature.voice.MicrophoneChoice
import dev.terncode.feature.voice.Microphones
import dev.terncode.feature.voice.Route
import dev.terncode.feature.voice.SoundTaker
import dev.terncode.feature.voice.Voice
import dev.terncode.feature.voice.VoicePhase
import dev.terncode.feature.voice.VoiceState
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.suspendCancellableCoroutine

/** Dictation for the composer: one at a time. Main thread. [begins]: before the microphone is taken. */
internal class VoiceDesk(context: Context, scope: CoroutineScope, private val backend: Backend, begins: () -> Unit) : Dictation {
    private val main = Handler(Looper.getMainLooper())
    private val prefs get() = backend.prefs.prefs.value
    private val voice = Voice(
        context, scope, { id -> backend.machine(id)?.let { backend.calls(id) } }, { Route.decode(prefs.voice) }, { prefs.voiceLanguage },
        MicrophoneChoice({ Microphones.decode(prefs.microphones) }) { seen -> main.post { remember(seen) } }, begins,
    )
    override val state: StateFlow<Dictated> = voice.state.map(::dictated).stateIn(scope, SharingStarted.Eagerly, Dictated())
    override val mayListen: Boolean get() = voice.mayListen

    private fun remember(seen: List<dev.terncode.feature.voice.Microphone>) {
        val order = Microphones.decode(prefs.microphones)
        val next = Microphones.remembered(order, seen)
        if (next != order) backend.prefs.change { it.copy(microphones = Microphones.encode(next)) }
    }

    private fun dictated(s: VoiceState) = Dictated(s.phase != VoicePhase.Off, s.phase == VoicePhase.Working, s.levels, s.seconds, s.words, s.error, s.silent, s.canRetry, s.wasCut)

    override fun start(done: (String) -> Unit) = voice.start(done)

    /** The recording itself, as a file of the message of [draftKey]; [done] hears its id once it is in the phone's own storage. */
    fun startSound(draftKey: String, m4a: Boolean, done: (String) -> Unit) = voice.startSound(taker(draftKey, m4a, done))

    /** The same with a recording that was cut off. */
    fun retrySound(draftKey: String, m4a: Boolean, done: (String) -> Unit) = voice.retrySound(taker(draftKey, m4a, done))

    private fun taker(draftKey: String, m4a: Boolean, done: (String) -> Unit) = SoundTaker(m4a) { file, name, mime ->
        val id = takeSound(backend.attachments, draftKey, file, name, mime)
        if (id != null) done(id)
        id != null
    }

    override fun stop() = voice.stop()

    override fun cancel() = voice.cancel()

    override fun leave() = voice.leave()

    override fun seen() = voice.seen()

    override fun shown() = voice.warm()

    override fun retry(done: (String) -> Unit) = voice.retry(done)

    companion object {
        /** If the user cancels before the copy reaches the composer, only that copy is removed. */
        suspend fun takeSound(desk: AttachDesk, draftKey: String, file: File, name: String, mime: String): String? =
            suspendCancellableCoroutine { waiting ->
                fun kept(id: String?) {
                    waiting.resume(id) { _, late, _ -> late?.let(desk::remove) }
                }
                val pick = { Picked(name, mime, kept = ::kept, isCancelled = { !waiting.isActive }) { file.inputStream() } }
                if (!desk.add(draftKey, listOf(pick))) kept(null)
            }
    }
}
