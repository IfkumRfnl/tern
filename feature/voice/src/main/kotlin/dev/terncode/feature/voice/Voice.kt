// A recording that goes along as sound, the missing model and the warming follow T3 Code apps/mobile/src/features/voice-input
// (rawAudio.ts, environmentTranscriber.ts) and packages/client-runtime/src/voice-input at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.compose.runtime.Immutable
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import java.io.File
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject

/** Where speech becomes text. */
@Immutable
sealed interface Route {
    /** Without a machine: what this phone has for it. */
    data object Phone : Route

    /** A model on a machine. */
    data class Machine(val environmentId: String) : Route

    /** A company, asked by a machine with its key. */
    data class Cloud(val environmentId: String, val provider: String, val model: String) : Route

    fun encode(): String = when (this) {
        Phone -> ""
        is Machine -> "m|$environmentId"
        is Cloud -> "c|$environmentId|$provider|$model"
    }

    companion object {
        fun decode(s: String): Route {
            val p = s.split('|')
            return when {
                p[0] == "m" && p.size == 2 -> Machine(p[1])
                p[0] == "c" && p.size == 4 -> Cloud(p[1], p[2], p[3])
                else -> Phone
            }
        }
    }
}

enum class VoicePhase { Off, Listening, Working }

/** [levels]: the last of them, 0 to 1. [words]: what was understood so far, where that is known. */
@Immutable
data class VoiceState(
    val phase: VoicePhase = VoicePhase.Off, val levels: List<Float> = emptyList(), val seconds: Int = 0, val words: String = "", val error: String = "",
    /** Nothing was understood: no failure. */
    val silent: Boolean = false,
    /** The recording was kept, because it did not become text: [Voice.retry]. */
    val canRetry: Boolean = false,
    /** It was made before the app was closed in the middle of it. */
    val wasCut: Boolean = false,
)

/** What is said, as text or as sound. Never sent by itself: whoever asked gets it. Main thread. [begins]: before the microphone is taken. */
class Voice(
    private val context: Context,
    private val scope: CoroutineScope,
    private val machine: (String) -> MachineCalls?,
    private val route: () -> Route,
    private val language: () -> String,
    private val microphones: MicrophoneChoice,
    private val begins: () -> Unit = {},
) {
    private val flow = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> get() = flow
    private var done: ((String) -> Unit)? = null
    private var recorder: Recorder? = null
    private var listener: Listener? = null
    private var clock: Job? = null
    private var work: Job? = null

    /** A recording that was not taken, as text or as sound; only until it is, or was put away. */
    private var kept: File? = null

    /** The recording that is made, or was kept, goes there. */
    private var taker: SoundTaker? = null
    private val warmed = HashMap<String, Long>()

    /** Not the cache, which Android empties when it likes. Samples and no header: one that was cut off can be read like any other. */
    private val recordings by lazy { File(context.noBackupFilesDir, "voice") }

    init {
        val born = System.currentTimeMillis()
        scope.launch {
            val cut = withContext(Dispatchers.IO) {
                val old = recordings.listFiles { f -> f.lastModified() < born }.orEmpty().sortedByDescending { it.lastModified() }
                val found = old.firstOrNull { it.length() >= SHORTEST && born - it.lastModified() < CUT_MS }
                old.forEach { if (it != found) it.delete() }
                found
            }
            withContext(Dispatchers.Main.immediate) {
                if (cut == null || !cut.exists() || kept != null || flow.value != VoiceState()) return@withContext
                kept = cut
                flow.value = VoiceState(error = "The app closed during a recording. What was said until then is still here.", canRetry = true, wasCut = true)
            }
        }
    }

    val mayListen: Boolean get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** [then] gets the text when [stop] was called and something was understood. */
    fun start(then: (String) -> Unit) {
        if (!mayBegin()) return
        done = then
        val ok = when (val r = route()) {
            Route.Phone -> Listener().also { listener = it }.start()
            is Route.Machine -> record(r.environmentId).also { if (it) scope.launch { machine(r.environmentId)?.http("api/voice/models/prepare", buildJsonObject { }) } }
            is Route.Cloud -> record(r.environmentId)
        }
        if (ok) runClock()
    }

    /** The recording itself is what is wanted. No machine is needed for that. */
    fun startSound(to: SoundTaker) {
        if (!mayBegin()) return
        taker = to
        record()
        runClock()
    }

    private fun mayBegin(): Boolean {
        // A recording that was not taken stays until the user drops it.
        if (flow.value.phase != VoicePhase.Off || taker != null && kept != null) return false
        drop()
        begins()
        flow.value = VoiceState(VoicePhase.Listening)
        return true
    }

    private fun runClock() {
        clock = scope.launch {
            while (true) {
                delay(1000)
                flow.update { it.copy(seconds = it.seconds + 1) }
                if (flow.value.seconds >= LIMIT) stop()
            }
        }
    }

    private fun record(environmentId: String): Boolean {
        if (machine(environmentId)?.online?.value != true) return fail("The machine that turns speech into text is not there")
        record()
        return true
    }

    private fun record() {
        // One at a time: what another left, because the app ended, goes now.
        context.cacheDir.listFiles { f -> f.name.startsWith("voice") }?.forEach { it.delete() }
        recordings.listFiles()?.forEach { it.delete() }
        recordings.mkdirs()
        lateinit var r: Recorder
        r = Recorder(
            context, File(recordings, "${System.nanoTime()}.pcm"), microphones,
            level = { level -> scope.launch(Dispatchers.Main.immediate) { if (recorder === r) heard(level) } },
            // What was said before the microphone or the disk gave up is not lost.
            failed = { scope.launch { if (recorder === r) if (flow.value.seconds > 1) stop() else fail("The microphone cannot be used now") } },
        )
        recorder = r
        r.start()
    }

    private fun heard(level: Float) = flow.update { s -> if (s.phase == VoicePhase.Listening) s.copy(levels = (s.levels + level).takeLast(BARS)) else s }

    fun stop() {
        if (flow.value.phase != VoicePhase.Listening) return
        clock?.cancel()
        flow.update { it.copy(phase = VoicePhase.Working) }
        listener?.takeIf { recorder == null }?.let { return it.finish() }
        val r = recorder ?: return cancel()
        recorder = null
        work = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Once detached, this job is the only owner of the recorder, even if Cancel comes immediately.
            var recorded: File? = null
            try {
                withContext(NonCancellable + Dispatchers.IO) { recorded = r.stop() }
            } catch (cancel: CancellationException) {
                recorded?.delete()
                throw cancel
            }
            become(checkNotNull(recorded))
        }
    }

    private suspend fun become(file: File, isAgain: Boolean = false) {
        val to = taker
        val text = try {
            if (to != null) return goAlong(file, to)
            if (file.length() < SHORTEST) "" else transcribe(file, isAgain)
        } catch (e: CancellationException) {
            file.delete()
            throw e
        }
        if (text == null) {
            kept = file
            flow.update { it.copy(canRetry = true) }
            return
        }
        file.delete()
        give(text)
    }

    private suspend fun goAlong(file: File, to: SoundTaker) {
        if (file.length() < SHORTEST) {
            taker = null
            file.delete()
            return give("")
        }
        if (to.attach(file, context.cacheDir)) {
            taker = null
            file.delete()
            done = null
            flow.value = VoiceState()
            return
        }
        fail("The recording could not be attached")
        kept = file
        taker = to
        flow.update { it.copy(canRetry = true) }
    }

    /** The same recording once more, on the machine that is chosen now. */
    fun retry(then: (String) -> Unit) {
        val file = kept ?: return
        if (flow.value.phase != VoicePhase.Off) return
        if (taker == null && route() == Route.Phone) {
            flow.update { it.copy(error = "The phone's own speech service reads no recordings. Choose an environment in Settings, Voice.") }
            return
        }
        kept = null
        done = then
        flow.value = VoiceState(VoicePhase.Working)
        work = scope.launch(start = CoroutineStart.UNDISPATCHED) { become(file, isAgain = true) }
    }

    /** The recording that was kept goes along as sound. */
    fun retrySound(to: SoundTaker) {
        if (kept == null || flow.value.phase != VoicePhase.Off) return
        if (taker == null) taker = to
        retry { }
    }

    private fun drop() {
        val file = kept ?: return
        kept = null
        taker = null
        file.delete()
    }

    /** Null when it failed and that was said. */
    private suspend fun transcribe(pcm: File, isAgain: Boolean): String? {
        val to = route()
        val id = (to as? Route.Machine)?.environmentId ?: (to as? Route.Cloud)?.environmentId ?: return null.also { fail("No machine is chosen that turns speech into text") }
        val m = machine(id) ?: return null.also { fail("The machine is not there") }
        val can = m.config.value.at("environment", "capabilities")
        val m4a = can.text("voiceM4a").let { it == "decode" || it == "passthrough" && to is Route.Cloud }
        // Short recordings are there before a phone has made them smaller. What failed goes as plain sound.
        val smaller = File(context.cacheDir, "voice-small.m4a")
        val body = File(context.cacheDir, "voice.body")
        val path = if (to is Route.Cloud) "api/voice/cloud/${to.provider}/transcribe" + (if (to.model.isEmpty()) "" else "?model=${java.net.URLEncoder.encode(to.model, "UTF-8")}") else "api/voice/transcribe"
        val answer = try {
            withContext(Dispatchers.IO) {
                val small = if (m4a && !isAgain && pcm.length() > WORTH) SpeechFiles.m4a(pcm, smaller) else null
                SpeechFiles.body(small ?: pcm, if (small != null) SoundKind.M4a else if (can.flag("voicePcm16")) SoundKind.Pcm16 else SoundKind.Float32, language(), body)
            }
            m.upload(path, body, "application/octet-stream", millis = if (to is Route.Machine) INFERENCE else LONG)
        } finally {
            smaller.delete()
            body.delete()
        }
        if (answer is Answer.Given) return answer.value.words("text")
        val isMissing = to is Route.Machine && answer is Answer.Refused && m.http("api/voice/status", null).value.text("state") == "missing-model"
        fail(if (isMissing) "${m.name} has no model that turns speech into text. Choose one in Settings, Voice, Advanced, then try again." else answer.trouble(m.name) ?: "It was not understood")
        return null
    }

    /**
     * The microphone is in sight: the chosen machine loads its model now, so that the first words do not wait for it. Only a
     * machine that can do so beside other work and keeps the model, and at most once in two minutes.
     */
    fun warm() {
        val id = (route() as? Route.Machine)?.environmentId ?: return
        val m = machine(id)?.takeIf { it.online.value } ?: return
        val now = System.nanoTime()
        if (warmed[id]?.let { now - it < WARM_NS } == true) return
        warmed[id] = now
        scope.launch {
            val s = m.http("api/voice/status", null).value
            if (!s.flag("supported") || !s.flag("supportsConcurrentPreparation") || s.text("modelUnloadTimeout") == "immediately" || s.text("state") == "missing-model") return@launch
            if (m.http("api/voice/models/prepare", buildJsonObject { }, WARM_MS) !is Answer.Given) warmed.remove(id)
        }
    }

    /** Whoever listened goes away. Words that were not finished go with them; a recording that is to go along is kept. */
    fun leave() {
        if (taker == null) cancel() else if (flow.value.phase == VoicePhase.Listening) stop()
    }

    fun cancel() {
        taker = null
        clock?.cancel()
        work?.cancel()
        listener?.end()
        listener = null
        recorder?.let { r -> thread { r.stop().delete() } }
        recorder = null
        done = null
        flow.value = VoiceState()
    }

    private fun give(text: String) {
        val to = done
        val clean = text.trim()
        done = null
        flow.value = VoiceState(error = if (clean.isEmpty()) "No speech was heard" else "", silent = clean.isEmpty())
        if (clean.isNotEmpty()) to?.invoke(clean)
    }

    private fun fail(words: String): Boolean {
        clock?.cancel()
        taker = null
        listener?.end()
        listener = null
        recorder?.let { r -> thread { r.stop().delete() } }
        recorder = null
        done = null
        flow.value = VoiceState(error = words)
        return false
    }

    fun seen() {
        drop()
        flow.update { it.copy(error = "", silent = false, canRetry = false, wasCut = false) }
    }

    /** The phone's own. It stops at every pause: what was said before is kept and it listens on. */
    private inner class Listener : RecognitionListener {
        private var said = ""
        private var recognizer: SpeechRecognizer? = null
        private var isEnding = false

        fun start(): Boolean {
            if (!SpeechRecognizer.isRecognitionAvailable(context) && !(Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))) return fail("This phone has nothing that turns speech into text. Choose a machine in Settings, Voice.")
            val r = if (Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
            recognizer = r
            r.setRecognitionListener(this)
            listen()
            return true
        }

        private fun listen() {
            recognizer?.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                if (Build.VERSION.SDK_INT >= 33) putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                language().takeIf { it != "auto" && it.isNotEmpty() }?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
            })
        }

        fun finish() {
            isEnding = true
            recognizer?.stopListening()
            // Some recognizers say nothing more after a pause.
            scope.launch {
                delay(3_000)
                if (listener === this@Listener) over(flow.value.words)
            }
        }

        fun end() {
            recognizer?.destroy()
            recognizer = null
        }

        private fun over(text: String) {
            end()
            listener = null
            give(text)
        }

        private fun textOf(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

        private fun joined(more: String) = listOf(said, more.trim()).filter { it.isNotEmpty() }.joinToString(" ")

        override fun onPartialResults(results: Bundle?) = flow.update { it.copy(words = joined(textOf(results))) }

        override fun onResults(results: Bundle?) {
            said = joined(textOf(results))
            flow.update { it.copy(words = said) }
            if (isEnding) over(said) else listen()
        }

        override fun onError(error: Int) {
            if (listener !== this) return
            when {
                isEnding -> over(said.ifEmpty { flow.value.words })
                error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> listen()
                else -> {
                    end()
                    listener = null
                    if (said.isNotEmpty()) give(said) else fail(
                        when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "The microphone is not allowed"
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "The phone's speech service needs the internet"
                            12, 13 -> "The phone's speech service does not have this language"
                            else -> "The phone's speech service did not work ($error)"
                        },
                    )
                }
            }
        }

        override fun onRmsChanged(rms: Float) = heard(((rms + 2) / 12f).coerceIn(0f, 1f))
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private companion object {
        const val LIMIT = 300
        const val BARS = 48
        const val SHORTEST = 6_400L

        /** Older ones are not offered any more. */
        const val CUT_MS = 24 * 60 * 60_000L
        const val LONG = 130_000L

        /** T3's for a model that runs on the machine (voice-input/environment.ts). */
        const val INFERENCE = 1_800_000L

        /** Ten seconds of sound. */
        const val WORTH = 320_000L
        const val WARM_MS = 120_000L
        const val WARM_NS = 120_000_000_000L
    }
}
