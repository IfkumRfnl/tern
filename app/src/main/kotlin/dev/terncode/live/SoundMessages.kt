// When a model takes sound, what is asked once and which file it gets follow T3 Code
// apps/mobile/src/features/voice-input/useVoiceInputController.ts and packages/shared/src/speech.ts (m4aRecordingName) at
// bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.feature.composer.SoundAsked
import dev.terncode.feature.composer.model.ModelKey

/** What is said goes along as it was said, for a model that hears (T3 "Raw audio"). */
internal class SoundMessages(private val backend: Backend, private val desk: VoiceDesk, private val draftKey: String, private val m4a: Boolean, private val settings: () -> Unit) : SoundAsked {
    override val isOn: Boolean get() = backend.prefs.prefs.value.rawAudio == ON
    override val isNew: Boolean get() = backend.prefs.prefs.value.rawAudio.isEmpty()

    override fun told() = backend.prefs.change { if (it.rawAudio.isEmpty()) it.copy(rawAudio = OFF) else it }

    override fun openSettings() = settings()

    override fun start(done: (String) -> Unit) = desk.startSound(draftKey, m4a, done)

    override fun retry(done: (String) -> Unit) = desk.retrySound(draftKey, m4a, done)

    companion object {
        const val ON = "on"
        const val OFF = "off"

        /** Null where the machine takes no files or the model does not hear. */
        fun of(backend: Backend, desk: VoiceDesk, environmentId: String, draftKey: String, model: ModelKey, settings: () -> Unit): SoundMessages? {
            val catalog = backend.catalog(environmentId).catalog
            if (catalog[model]?.hears != true) return null
            val can = backend.calls(environmentId).config.value.at("environment", "capabilities")
            if (can.at("fileAttachments").long("maxUploadBytes") == null) return null
            // The file may be up before the user goes to another agent: it has to be one that all of them read.
            val m4a = can.text("voiceM4a") == "decode" || readsM4a(catalog.driver(model)) && catalog.models.none { (it.hears || catalog.driver(it.key) == "acpRegistry") && !readsM4a(catalog.driver(it.key)) }
            return SoundMessages(backend, desk, draftKey, m4a, settings)
        }

        private fun readsM4a(driver: String) = driver == "codex" || driver == "antigravity"
    }
}
