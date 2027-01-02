// The steps of a reading, what the one button does in each and when it ends follow T3 Code packages/client-runtime/src/readAloud.ts
// and apps/mobile/src/features/read-aloud/playback.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.value
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AloudStep { Loading, Playing, Paused }

/** What is read: message [id] of [place], a thread. */
@Immutable
data class Reading(val place: String, val id: String, val step: AloudStep, val speed: Float)

/** The words read of a reply: [text], as [SpokenReply] makes it. */
@Immutable
data class Said(val place: String, val id: String, val text: String)

/** The word that is heard now: its place in [Said.text]. Empty where only the place is known. */
@Immutable
data class SaidWord(val from: Int, val to: Int)

/**
 * Reads replies aloud, one at a time: another one, a dictation, or the thread being left ends it; somebody else's sound pauses
 * it. Holds nothing of the phone's or a machine's while nothing is read. Main thread.
 */
@Stable
class ReadAloud(
    private val context: Context,
    private val scope: CoroutineScope,
    private val machine: (String) -> MachineCalls?,
    private val choices: () -> AloudChoices,
    /** The microphone is on. */
    private val isListening: () -> Boolean,
    private val tell: (String) -> Unit,
    private val usingMachine: (String?) -> Unit,
) {
    private var current: Reading? by mutableStateOf(null)
    val now: Reading? get() = current

    /** What is read, once it is known, and the word of it that is heard: apart from [now], as it changes with every word. */
    var said: Said? by mutableStateOf(null)
        private set
    var word: SaidWord? by mutableStateOf(null)
        private set
    private var reader: Reader? = null
    private var work: Job? = null
    private var inBackground = true
    private var backgroundMachine: String? = null
    private val focus = SoundFocus(context, ::pause)
    private val catalogs = HashMap<String, VoiceCatalog>()

    /** The button of a reply: reads, gives up while nothing is heard yet, stops, or goes on. */
    fun press(place: String, id: String, markdown: String) {
        val r = now?.takeIf { it.place == place && it.id == id } ?: return start(place, id, markdown, choices())
        if (r.step == AloudStep.Paused) resume() else stop()
    }

    private fun set(r: Reading) {
        current = r
        usingMachine(backgroundMachine.takeUnless { r.step == AloudStep.Paused })
        AloudService.changed(this)
    }

    /** Reads the reply from the place in its spoken text that [from] finds, a word chosen in it; from its start when that finds none. */
    fun readFrom(place: String, id: String, markdown: String, from: (String) -> Int?) = start(place, id, markdown, choices(), from)

    /** Goes on from the word at [at] of [said], if that is what is read. Paused, it reads again: a tap on a word asks to hear it. */
    fun seek(place: String, id: String, at: Int) {
        val r = now?.takeIf { it.place == place && it.id == id } ?: return
        val reads = reader ?: return
        val text = said?.text ?: return
        if (r.step == AloudStep.Paused) {
            if (isListening()) return tell("Finish recording before reading aloud.")
            if (!focus.take()) return tell("Something else is playing")
            if (inBackground) AloudService.begin(context, this)
        }
        val start = SpokenReply.wordAt(text, at).first
        word = SaidWord(start, start)
        val isAtOnce = reads.seek(start)
        if (now?.id == id) set(r.copy(step = if (isAtOnce) AloudStep.Playing else AloudStep.Loading))
    }

    fun start(place: String, id: String, markdown: String, c: AloudChoices, from: ((String) -> Int?)? = null) {
        stop()
        if (!c.isOn) return
        if (isListening()) return tell("Finish recording before reading aloud.")
        inBackground = c.inBackground
        backgroundMachine = c.environmentId.takeIf { inBackground && c.needsMachine }
        set(Reading(place, id, AloudStep.Loading, c.speed))
        if (inBackground) AloudService.begin(context, this)
        (context.applicationContext as Application).registerActivityLifecycleCallbacks(front)
        work = scope.launch {
            val (text, at) = withContext(Dispatchers.Default) {
                val text = SpokenReply.of(markdown, c.skipsCode)
                text to (from?.invoke(text)?.let { SpokenReply.wordAt(text, it).first }?.takeIf { it < text.length } ?: 0)
            }
            if (text.isBlank()) return@launch over("There is nothing to read in this reply")
            said = Said(place, id, text)
            val r = readerOf(text, at, c) ?: return@launch
            reader = r
            if (now?.step == AloudStep.Paused) return@launch
            if (focus.take()) r.play() else over("Something else is playing")
        }
    }

    private suspend fun readerOf(text: String, at: Int, c: AloudChoices): Reader? {
        val events = Events()
        if (!c.needsMachine) {
            val guess = if (c.voice.isEmpty() && c.language == "auto") withContext(Dispatchers.Default) { PhoneReader.languageOf(context, text) } else null
            return PhoneReader(context, text, at, c, guess, events)
        }
        val m = machine(c.environmentId)
        if (m == null || !m.online.value) return null.also { over(if (m == null) "Choose an environment for reading aloud in Settings, Voice." else "${m.name} is not there") }
        val key = "${m.environmentId} ${c.provider.wire}"
        val catalog = catalogs[key] ?: run {
            val answer = m.http("api/voice/synthesis/${c.provider.wire}/models", null)
            val o = answer.value ?: return null.also { over(aloudTrouble(answer, c.provider, m.name)) }
            // One that failed is asked for again the next time.
            VoiceCatalog.read(o).also { if (it.error.isEmpty() && it.start.isNotEmpty()) catalogs[key] = it }
        }
        return MachineReader(context.cacheDir, scope, m, catalog, text, at, c, events)
    }

    /** Of the reader that is made with it. */
    private inner class Events : ReaderEvents {
        private val of = now
        private val isMine get() = now.let { it != null && it.place == of?.place && it.id == of.id }

        override fun started() {
            now?.let { if (isMine && it.step == AloudStep.Loading) set(it.copy(step = AloudStep.Playing)) }
        }

        override fun word(from: Int, to: Int) {
            if (isMine) word = SaidWord(from, to)
        }

        override fun finished() {
            if (isMine) stop()
        }

        override fun failed(words: String) {
            if (isMine) over(words)
        }
    }

    private fun over(words: String) {
        stop()
        tell(words)
    }

    fun pause() {
        val r = now ?: return
        if (r.step == AloudStep.Paused) return
        set(r.copy(step = AloudStep.Paused))
        reader?.pause()
        focus.release()
    }

    fun resume() {
        val r = now?.takeIf { it.step == AloudStep.Paused } ?: return
        if (isListening()) return tell("Finish recording before reading aloud.")
        if (!focus.take()) return tell("Something else is playing")
        set(r.copy(step = if (reader == null) AloudStep.Loading else AloudStep.Playing))
        // It ends during a long pause.
        if (inBackground) AloudService.begin(context, this)
        reader?.play()
    }

    /** Another speed for what is read now. */
    fun speed(value: Float) {
        val r = now ?: return
        set(r.copy(speed = value))
        reader?.speed(value)
    }

    fun stop() {
        if (now == null) return
        current = null
        backgroundMachine = null
        usingMachine(null)
        said = null
        word = null
        AloudService.end(context)
        work?.cancel()
        work = null
        reader?.stop()
        reader = null
        focus.release()
        (context.applicationContext as Application).unregisterActivityLifecycleCallbacks(front)
    }

    /** [place] is shown now: what another thread is read out of ends. */
    fun shown(place: String) {
        if (now?.place != place) stop()
    }

    /** [place] is closed. */
    fun left(place: String) {
        if (now?.place == place) stop()
    }

    /** Only while something is read, and only for those who want it to end with the screen. */
    private val front = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStopped(activity: Activity) {
            if (!inBackground && !activity.isChangingConfigurations) pause()
        }

        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    companion object {
        /** What the settings read, and where. */
        const val PREVIEW = "preview"
        const val PREVIEW_WORDS = "This is T3 Code. Your agent's response is ready to read aloud."
    }
}
