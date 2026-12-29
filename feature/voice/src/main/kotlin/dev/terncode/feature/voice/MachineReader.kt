// How speech is asked for, fetched and paced follows T3 Code packages/client-runtime/src/readAloud.ts and
// packages/contracts/src/environmentHttp.ts (startSynthesis) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.PlaybackParams
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.value
import dev.terncode.calls.words
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Speech that a machine makes, played while it is made. A long reply is asked for in pieces, one after the other. */
internal class MachineReader(
    private val folder: File, private val scope: CoroutineScope, private val machine: MachineCalls, private val catalog: VoiceCatalog, private val text: String, from: Int, private val choices: AloudChoices, private val events: ReaderEvents,
) : Reader {
    /** The word it begins at; what it is given begins with that word's sentence, so that the voice knows how to say it. */
    private var first = from
    private var parts = partsFrom(from)
    private var next = 0
    private var part = 0..0
    private var token = ""
    private var words: SpeechWords? = null
    private var timing: Job? = null
    private var marking: Job? = null

    /** Where in the speech of [part] the sound of [player] begins. */
    private var opensAt = 0.0
    private var wants = false
    private var pace = choices.speed
    private var work: Job? = null
    private var source: Growing? = null
    private var player: MediaPlayer? = null
    private var isReady = false
    private val model = catalog.modelOf(choices.model)

    /** What the player has to add to what the provider did already. */
    private val rate: Float get() = if (catalog.paces(model)) pace / choices.speed else pace

    override fun play() {
        wants = true
        if (player != null) run() else if (work == null) begin()
    }

    private fun run() {
        val p = player ?: return
        if (!isReady || !wants) return
        p.start()
        if (p.playbackParams.speed != rate) p.playbackParams = PlaybackParams().setSpeed(rate)
        events.started()
        mark()
    }

    private fun partsFrom(at: Int) = SpokenReply.parts(text, MOST, SpokenReply.sentenceStart(text, at))

    private fun begin() {
        val part = parts.getOrNull(next++) ?: return events.finished()
        this.part = part
        opensAt = 0.0
        val skipped = (first - part.first).coerceAtLeast(0)
        work = scope.launch {
            val answer = machine.http("api/voice/synthesis/${choices.provider.wire}/stream", buildJsonObject {
                put("text", text.substring(part.first, part.last + 1))
                put("model", model)
                put("voice", choices.voice)
                put("speed", choices.speed)
                put("language", choices.language)
                if (skipped > 0) put("from", skipped)
            }, WAIT_MS)
            val token = answer.value.words("token")
            if (token.isEmpty()) return@launch fail(aloudTrouble(answer, choices.provider, machine.name))
            this@MachineReader.token = token
            time(text.substring(part.first, part.last + 1), token)
            sound(token)
        }
    }

    /** The speech of [token] from [opensAt] on, played as it comes. */
    private suspend fun sound(token: String) {
        folder.listFiles { f -> f.name.startsWith(FILE) }?.forEach { it.delete() }
        val s = Growing(File(folder, "$FILE${System.nanoTime()}.mp3")).also { source = it }
        open(s)
        val status = machine.stream(PATH, if (opensAt > 0) mapOf("token" to token, "at" to opensAt.toString()) else mapOf("token" to token), received = s::put)
        if (status in 200..299) s.end() else {
            s.close()
            if (source === s) fail("The speech from ${machine.name} did not come")
        }
    }

    /** Which word is said when, as far as the machine knows by now; without that it is read all the same. */
    private fun time(spoken: String, token: String) {
        val w = SpeechWords(spoken).also { words = it }
        timing = scope.launch {
            while (isActive) {
                val had = w.size
                val answer = machine.http("api/voice/synthesis/timings", buildJsonObject {
                    put("token", token)
                    put("after", had)
                }, WAIT_MS).value as? JsonObject ?: return@launch
                if (w.add(answer)) return@launch
                if (w.size == had) delay(LOOK_MS)
            }
        }
    }

    /** Says each word as it is heard. */
    private fun mark() {
        marking?.cancel()
        marking = scope.launch {
            var last = -1
            while (isActive) {
                val p = player?.takeIf { isReady } ?: return@launch
                val w = words ?: return@launch
                val now = opensAt + p.currentPosition / 1000.0
                val i = w.indexAt(now)
                if (i >= 0 && i != last) events.word(part.first + w.startOf(i), part.first + w.endOf(i))
                last = i
                val ahead = w.secondsOf(i + 1)?.let { ((it - now) / rate * 1000).toLong() } ?: LOOK_MS
                delay(ahead.coerceIn(SOONEST_MS, LOOK_MS))
            }
        }
    }

    override fun seek(at: Int): Boolean {
        wants = true
        val seconds = if (at in maxOf(first, part.first)..part.last && token.isNotEmpty()) words?.secondsAt(at - part.first) else null
        val kept = token
        silence()
        if (seconds == null) {
            close()
            first = at
            parts = partsFrom(at)
            next = 0
            begin()
        } else {
            // A stream that still grows cannot be moved in: the machine sends it again from there.
            opensAt = seconds
            work = scope.launch { sound(kept) }
        }
        return false
    }

    private fun open(s: Growing) {
        val p = MediaPlayer()
        player = p
        isReady = false
        p.setAudioAttributes(SoundFocus.SPEECH)
        p.setOnPreparedListener {
            if (player !== p) return@setOnPreparedListener
            isReady = true
            run()
        }
        p.setOnCompletionListener {
            if (player !== p) return@setOnCompletionListener
            close()
            begin()
        }
        p.setOnErrorListener { _, _, _ ->
            if (player === p) fail("Could not play the generated speech")
            true
        }
        try {
            p.setDataSource(s)
            p.prepareAsync()
        } catch (_: Exception) {
            fail("Could not play the generated speech")
        }
    }

    private fun fail(words: String) {
        close()
        events.failed(words)
    }

    override fun pause() {
        wants = false
        marking?.cancel()
        player?.takeIf { isReady && it.isPlaying }?.pause()
    }

    override fun speed(value: Float) {
        pace = value
        val p = player ?: return
        // Set while it is paused, it would start it.
        if (isReady && p.isPlaying) p.playbackParams = PlaybackParams().setSpeed(rate)
    }

    private fun close() {
        silence()
        timing?.cancel()
        timing = null
        words = null
        token = ""
    }

    /** What is heard ends; what is known of the speech stays. */
    private fun silence() {
        marking?.cancel()
        marking = null
        val s = source
        val p = player
        source = null
        player = null
        isReady = false
        // First what the player waits for, else its end waits too.
        s?.close()
        p?.release()
        work?.cancel()
        work = null
    }

    override fun stop() {
        wants = false
        close()
    }

    companion object {
        /** T3 `SPEECH_SYNTHESIS_MAX_TEXT`. */
        private const val MOST = 32_000
        private const val LOOK_MS = 250L
        private const val SOONEST_MS = 15L
        private const val WAIT_MS = 130_000L
        private const val PATH = "/api/voice/synthesis/audio"
        private const val FILE = "aloud-"
    }
}

/** A file that is played while it still grows. Gone when it is closed. */
private class Growing(private val file: File) : MediaDataSource() {
    private val lock = Object()
    private val data = RandomAccessFile(file, "rw")
    private var size = 0L
    private var isWhole = false
    private var isClosed = false

    /** False: nobody wants more. */
    fun put(bytes: ByteArray, n: Int): Boolean = synchronized(lock) {
        if (isClosed) return false
        data.seek(size)
        data.write(bytes, 0, n)
        size += n
        lock.notifyAll()
        true
    }

    fun end() = synchronized(lock) {
        isWhole = true
        lock.notifyAll()
    }

    override fun readAt(position: Long, buffer: ByteArray, offset: Int, count: Int): Int = synchronized(lock) {
        if (count == 0) return 0
        while (position >= size && !isWhole && !isClosed) lock.wait()
        if (isClosed || position >= size) return -1
        data.seek(position)
        data.read(buffer, offset, minOf(count.toLong(), size - position).toInt())
    }

    override fun getSize(): Long = synchronized(lock) { if (isWhole) size else -1 }

    override fun close() = synchronized(lock) {
        if (isClosed) return
        isClosed = true
        data.close()
        file.delete()
        lock.notifyAll()
    }
}
