package dev.terncode.feature.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.math.max

/** Which microphone a recording takes, and which ones were there. */
class MicrophoneChoice(val order: () -> List<Microphone>, val seen: (List<Microphone>) -> Unit)

/** [RATE], one channel, 16 bits, into a file. [level] and [failed] are called on its own thread. */
internal class Recorder(private val context: Context, private val file: File, private val choice: MicrophoneChoice, private val level: (Float) -> Unit, private val failed: () -> Unit) {
    @Volatile
    private var isOn = true
    private var worker: Thread? = null

    fun start() {
        worker = thread(name = "tern-voice") {
            val route = MicrophoneRoute(context.getSystemService(AudioManager::class.java), choice.order(), choice.seen)
            val record = try {
                open(route)
            } catch (_: RuntimeException) {
                null
            }
            try {
                if (record == null) failed() else write(record)
            } catch (_: IOException) {
                failed()
            } finally {
                record?.release()
                route.release()
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun open(route: MicrophoneRoute): AudioRecord? {
        val least = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (least <= 0) return null
        val record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(least, RATE))
        if (record.state == AudioRecord.STATE_INITIALIZED) {
            route.take(record)
            record.startRecording()
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) return record
        }
        record.release()
        return null
    }

    private fun write(record: AudioRecord) {
        val buffer = ByteArray(RATE / 10 * 2)
        file.outputStream().buffered().use { out ->
            while (isOn) {
                val n = record.read(buffer, 0, buffer.size)
                if (n <= 0) break
                out.write(buffer, 0, n)
                level(loudness(buffer, n))
            }
        }
        record.stop()
    }

    /** What was recorded. Waits for the last of it: not on the main thread. */
    fun stop(): File {
        isOn = false
        worker?.join(STOP_MS)
        return file
    }

    private companion object {
        const val STOP_MS = 4_000L
    }
}
