// Follows T3 Code packages/shared/src/speech.ts (voiceMessageDuration) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.Attachment

/** A recording among the attachments is said as what it is and not by its file's name. */
internal object VoiceNames {
    private val SMALL = Regex("recording-\\d{13}-(\\d{1,9})ms\\.m4a")
    private val PLAIN = Regex("(?:Voice(?: [1-9]\\d*)?|recording-\\d{13})\\.wav")

    /** "Voice 0:12", or null for any other file. */
    fun shown(a: Attachment): String? {
        val millis = SMALL.matchEntire(a.name)?.groupValues?.get(1)?.toLong() ?: if (PLAIN.matches(a.name) && a.size > 44) (a.size - 44) / 32 else return null
        val seconds = (millis + 500) / 1000
        return "Voice %d:%02d".format(seconds / 60, seconds % 60)
    }
}
