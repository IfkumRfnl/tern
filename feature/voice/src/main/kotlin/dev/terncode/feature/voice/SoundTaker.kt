package dev.terncode.feature.voice

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Copies a recording to the message. Only a successful handoff lets the recorder discard the original. */
class SoundTaker(private val m4a: Boolean, private val put: suspend (file: File, name: String, mime: String) -> Boolean) {
    internal suspend fun attach(pcm: File, cache: File): Boolean {
        val now = System.currentTimeMillis()
        val millis = pcm.length() * 1000 / (RATE * 2)
        val small = File(cache, "voice-${pcm.nameWithoutExtension}.m4a")
        val wave = File(cache, "voice-${pcm.nameWithoutExtension}.wav")
        try {
            val sound = withContext(Dispatchers.IO) {
                val encoded = if (m4a) SpeechFiles.m4a(pcm, small) else null
                encoded ?: runCatching { SpeechFiles.wav(pcm, wave) }.getOrNull()
            } ?: return false
            return if (sound == small) put(sound, "recording-$now-${millis}ms.m4a", "audio/mp4")
            else put(sound, "recording-$now.wav", "audio/wav")
        } finally {
            // Even a cancelled conversion or a late file picker must not leave audio in the cache.
            if (m4a) small.delete()
            wave.delete()
        }
    }
}
