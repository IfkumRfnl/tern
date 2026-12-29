// How a recording is framed follows T3 Code packages/shared/src/speech.ts (encodeSpeechPcmRequest, encodeSpeechWav,
// m4aRecordingName) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What is recorded: 16 kHz, one channel, 16 bits. */
internal const val RATE = 16_000

/** What a machine reads of a recording. A machine that does not know a kind would take it for noise. */
internal enum class SoundKind(val flag: Int) { Float32(0), Pcm16(0x8000_0000.toInt()), M4a(0x4000_0000) }

/** 0 to 1 from -60 decibels up. */
internal fun loudness(pcm: ByteArray, n: Int): Float {
    var sum = 0.0
    var i = 0
    while (i + 1 < n) {
        val s = (pcm[i].toInt() and 255) or (pcm[i + 1].toInt() shl 8)
        sum += s.toDouble() * s
        i += 2
    }
    val rms = sqrt(sum / max(1, n / 2)) / 32768.0
    if (rms <= 0) return 0f
    return ((20 * log10(rms) + 60) / 60).coerceIn(0.0, 1.0).toFloat()
}

internal object SpeechFiles {
    /** How the machine wants a recording: the length of the options with the kind of sound in its high bits, the options, the sound. */
    fun body(sound: File, kind: SoundKind, language: String, into: File): File {
        val options = buildJsonObject {
            put("speechLanguage", language.ifEmpty { "auto" })
            put("speechTranslateToEnglish", false)
            put("speechCustomWords", JsonArray(emptyList()))
            put("speechRemoveFillerWords", true)
            put("speechSilenceFiltering", true)
        }.toString().toByteArray()
        DataOutputStream(into.outputStream().buffered()).use { out ->
            out.writeInt(Integer.reverseBytes(options.size or kind.flag))
            out.write(options)
            sound.inputStream().use { input ->
                when (kind) {
                    SoundKind.Float32, SoundKind.Pcm16 -> writeSamples(input, out, floats = kind == SoundKind.Float32)
                    SoundKind.M4a -> input.copyTo(out)
                }
            }
        }
        return into
    }

    /** A short read need not be the end. Only at EOF can we drop an incomplete 16-bit sample. */
    internal fun readSamples(pcm: InputStream, buffer: ByteArray): Int {
        require(buffer.isNotEmpty() && buffer.size % 2 == 0)
        var size = 0
        while (size < buffer.size) {
            val n = pcm.read(buffer, size, buffer.size - size)
            if (n < 0) break
            size += n
        }
        return size / 2 * 2
    }

    /** Complete 16-bit samples, widened to floats only for speech models that need them. */
    private fun writeSamples(pcm: InputStream, out: OutputStream, floats: Boolean) {
        val from = ByteArray(16 * 1024)
        val to = if (floats) ByteBuffer.allocate(from.size * 2).order(ByteOrder.LITTLE_ENDIAN) else null
        while (true) {
            val n = readSamples(pcm, from)
            if (n == 0) return
            if (to == null) {
                out.write(from, 0, n)
                continue
            }
            to.clear()
            for (i in 0 until n / 2) to.putFloat(((from[2 * i].toInt() and 255) or (from[2 * i + 1].toInt() shl 8)) / 32768f)
            out.write(to.array(), 0, to.position())
        }
    }

    fun wav(pcm: File, into: File): File {
        val bytes = (pcm.length() / 2 * 2).toInt()
        val head = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + bytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(RATE).putInt(RATE * 2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(bytes)
        into.outputStream().buffered().use { out ->
            out.write(head.array())
            pcm.inputStream().use { writeSamples(it, out, floats = false) }
        }
        return into
    }

    /** A tenth of the size, by the phone's own encoder. Null when it cannot: the samples are sent as they are then. */
    fun m4a(pcm: File, into: File): File? = try {
        encode(pcm, into)
        into.takeIf { it.length() > 0 }
    } catch (_: Exception) {
        into.delete()
        null
    }

    private fun encode(pcm: File, into: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BITS)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val muxer = MediaMuxer(into.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                pcm.inputStream().use { pump(it, codec, muxer) }
                muxer.stop()
            } finally {
                muxer.release()
            }
            codec.stop()
        } finally {
            codec.release()
        }
    }

    private fun pump(pcm: InputStream, codec: MediaCodec, muxer: MediaMuxer) {
        val info = MediaCodec.BufferInfo()
        var part = ByteArray(0)
        var track = -1
        var samples = 0L
        var isRead = false
        while (true) {
            val slot = if (isRead) -1 else codec.dequeueInputBuffer(WAIT_US)
            if (slot >= 0) {
                val room = checkNotNull(codec.getInputBuffer(slot))
                val size = room.capacity() / 2 * 2
                if (part.size != size) part = ByteArray(size)
                val n = readSamples(pcm, part)
                room.clear()
                room.put(part, 0, n)
                isRead = n < size
                codec.queueInputBuffer(slot, 0, n, samples * 1_000_000 / RATE, if (isRead) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                samples += n / 2
            }
            var out = codec.dequeueOutputBuffer(info, if (isRead) WAIT_US else 0)
            while (out != MediaCodec.INFO_TRY_AGAIN_LATER) {
                if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                } else if (out >= 0) {
                    val isSound = info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
                    if (isSound) muxer.writeSampleData(track, checkNotNull(codec.getOutputBuffer(out)), info)
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                out = codec.dequeueOutputBuffer(info, 0)
            }
        }
    }

    private const val BITS = 48_000
    private const val WAIT_US = 10_000L
}
