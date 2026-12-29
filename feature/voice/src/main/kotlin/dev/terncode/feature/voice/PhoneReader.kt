// Pausing as stopping and going on from the last word follow T3 Code apps/mobile/src/features/read-aloud/playback.ts at
// bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice as PhoneVoice
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextLanguage
import java.util.Locale

/** Reads one text. Main thread. */
internal interface Reader {
    /** From the start, or from where it was paused. */
    fun play()
    fun pause()
    fun speed(value: Float)

    /** Reads on from the word at [at] of its text, also when it was paused. False: that has to be made first. */
    fun seek(at: Int): Boolean

    /** Over, and everything it held is given back. */
    fun stop()
}

/** Main thread. After [finished] or [failed] nothing follows. */
internal interface ReaderEvents {
    fun started()

    /** What is heard now: from [from] to [to] of the text; empty where only its start is known. */
    fun word(from: Int, to: Int)
    fun finished()
    fun failed(words: String)
}

/** By the phone's own voices. [guess]: the language of the text, for a phone whose voice speaks another. */
internal class PhoneReader(private val context: Context, private val text: String, from: Int, private val choices: AloudChoices, private val guess: Locale?, private val events: ReaderEvents) : Reader {
    private val main = Handler(Looper.getMainLooper())
    private var speech: TextToSpeech? = null
    private var isReady = false
    private var wants = false
    private var pace = choices.speed

    /** The next word. */
    private var at = from

    /** What an earlier one says is not heard any more. */
    private var round = 0

    override fun play() {
        wants = true
        if (speech == null) speech = TextToSpeech(context) { status -> main.post { ready(status) } } else if (isReady) speak()
    }

    private fun ready(status: Int) {
        val s = speech ?: return
        if (status != TextToSpeech.SUCCESS) return events.failed("This phone has no voice to read with. Install one in its text-to-speech settings.")
        s.setAudioAttributes(SoundFocus.SPEECH)
        s.setOnUtteranceProgressListener(Progress())
        runCatching { choose(s) }
        isReady = true
        if (wants) speak()
    }

    private fun choose(s: TextToSpeech) {
        val named = if (choices.voice.isEmpty()) null else s.voices?.firstOrNull { it.name == choices.voice }
        if (named != null) {
            s.voice = named
            return
        }
        val language = if (choices.language == "auto") guess?.takeIf { it.language != s.voice?.locale?.language } else Locale.forLanguageTag(choices.language)
        if (language != null && s.isLanguageAvailable(language) >= TextToSpeech.LANG_AVAILABLE) s.language = language
    }

    private fun speak() {
        val s = speech ?: return
        val mine = ++round
        s.setSpeechRate(pace)
        SoundFocus.beHeard()
        // Short pieces: a voice that does not say where it is goes on from the last of them.
        val parts = SpokenReply.parts(text, minOf(PIECE, TextToSpeech.getMaxSpeechInputLength()), at)
        if (parts.isEmpty()) return events.finished()
        parts.forEachIndexed { i, p ->
            val id = "$mine:${p.first}:${if (i == parts.lastIndex) -1 else p.last + 1}"
            if (s.speak(text.substring(p.first, p.last + 1), if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id) != TextToSpeech.SUCCESS) {
                round++
                s.stop()
                return events.failed("The phone's voice did not work")
            }
        }
    }

    override fun pause() {
        wants = false
        round++
        speech?.stop()
    }

    override fun seek(at: Int): Boolean {
        this.at = at
        play()
        return isReady
    }

    override fun speed(value: Float) {
        pace = value
        if (wants && isReady) speak()
    }

    override fun stop() {
        wants = false
        round++
        speech?.shutdown()
        speech = null
    }

    private inner class Progress : UtteranceProgressListener() {
        private fun heard(id: String?, what: (start: Int, end: Int) -> Unit) {
            val (r, start, end) = id?.split(':')?.mapNotNull { it.toIntOrNull() }?.takeIf { it.size == 3 } ?: return
            main.post { if (r == round && speech != null) what(start, end) }
        }

        override fun onStart(id: String?) = heard(id) { first, _ ->
            events.started()
            events.word(first, first)
        }

        override fun onRangeStart(id: String?, start: Int, end: Int, frame: Int) = heard(id) { first, _ ->
            at = first + start
            if (end > start) events.word(at, first + end) else SpokenReply.wordAt(text, at).let { events.word(it.first, it.second) }
        }

        override fun onDone(id: String?) = heard(id) { _, end -> if (end < 0) events.finished() else at = end }

        @Deprecated("Deprecated in Java")
        override fun onError(id: String?) = failed(id)

        override fun onError(id: String?, code: Int) = failed(id)

        private fun failed(id: String?) = heard(id) { _, _ ->
            round++
            events.failed("The phone's voice did not work")
        }
    }

    companion object {
        private const val PIECE = 600
        private const val LOOKED_AT = 600

        /** The language of [text], where the phone is sure. Not on the main thread. */
        fun languageOf(context: Context, text: String): Locale? = runCatching {
            val found = context.getSystemService(TextClassificationManager::class.java).textClassifier.detectLanguage(TextLanguage.Request.Builder(text.take(LOOKED_AT)).build())
            if (found.localeHypothesisCount == 0) null else found.getLocale(0).let { l -> if (found.getConfidenceScore(l) >= 0.7f) l.toLocale() else null }
        }.getOrNull()

        /** The phone's voices that need no internet first. Null when it has no speech. */
        fun voices(context: Context, done: (List<PhoneVoice>?) -> Unit) {
            var s: TextToSpeech? = null
            val main = Handler(Looper.getMainLooper())
            s = TextToSpeech(context) { status ->
                main.post {
                    val all = if (status == TextToSpeech.SUCCESS) runCatching { s?.voices?.filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() } }.getOrNull() else null
                    s?.shutdown()
                    done(all?.sortedWith(compareBy({ it.locale.displayName }, { it.isNetworkConnectionRequired }, { it.name })))
                }
            }
        }
    }
}
