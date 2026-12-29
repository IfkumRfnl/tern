package dev.terncode.live

import dev.terncode.feature.thread.view.ReadsAloud
import dev.terncode.feature.thread.view.SpokenStep
import dev.terncode.feature.thread.view.SpokenText
import dev.terncode.feature.voice.AloudStep
import dev.terncode.feature.voice.ReadAloud
import dev.terncode.feature.voice.VoiceChoices

/** The replies of the thread [place], read aloud. [reads] is what reads, once something was; [make] makes it. */
internal class AloudDesk(private val place: String, private val reads: () -> ReadAloud?, private val make: () -> ReadAloud?) : ReadsAloud {
    override val isOffered: Boolean get() = VoiceChoices.readsAloud

    override fun stepOf(messageId: String): SpokenStep = when (reads()?.now?.takeIf { it.place == place && it.id == messageId }?.step) {
        null -> SpokenStep.Quiet
        AloudStep.Loading -> SpokenStep.Preparing
        AloudStep.Playing -> SpokenStep.Reading
        AloudStep.Paused -> SpokenStep.Paused
    }

    override val reading: SpokenText? get() = reads()?.said?.takeIf { it.place == place }?.let { SpokenText(it.id, it.text) }

    override val word: IntRange? get() = reads()?.takeIf { it.said?.place == place }?.word?.let { it.from until it.to }

    override fun readFrom(messageId: String, markdown: String, from: (String) -> Int?) {
        make()?.readFrom(place, messageId, markdown, from)
    }

    override fun seek(messageId: String, at: Int) {
        reads()?.seek(place, messageId, at)
    }

    override fun press(messageId: String, markdown: String) {
        make()?.press(place, messageId, markdown)
    }
}
