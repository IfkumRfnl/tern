package dev.terncode.feature.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper

/** The right to be heard, for speech: [lost] when somebody else speaks or the headphones are pulled out. Main thread. */
internal class SoundFocus(private val context: Context, private val lost: () -> Unit) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(SPEECH).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener { if (it < 0) lost() }.build()
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = lost()
    }
    private var isHeld = false

    fun take(): Boolean {
        if (isHeld) return true
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        isHeld = true
        context.registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        return true
    }

    fun release() {
        if (!isHeld) return
        isHeld = false
        context.unregisterReceiver(noisy)
        audio.abandonAudioFocusRequest(request)
    }

    companion object {
        val SPEECH: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

        /**
         * A quarter of a second of nothing. Android gives a headset's buttons to the app that played last, and the phone's voices
         * are played by another one.
         */
        fun beHeard() {
            runCatching {
                val none = ShortArray(RATE / 4)
                val track = AudioTrack.Builder().setAudioAttributes(SPEECH).setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(none.size * 2)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()).build()
                Handler(Looper.getMainLooper()).postDelayed(track::release, 1_000)
                track.write(none, 0, none.size)
                track.play()
            }
        }
    }
}
