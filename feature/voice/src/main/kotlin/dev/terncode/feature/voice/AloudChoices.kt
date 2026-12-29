// The settings and what a provider says no with follow T3 Code packages/contracts/src/readAloud.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import androidx.compose.runtime.Immutable
import dev.terncode.calls.Answer
import dev.terncode.calls.flag
import dev.terncode.calls.fields
import dev.terncode.calls.asText
import dev.terncode.calls.double
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.maybe
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import dev.terncode.calls.words
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Who reads. [Off] has no button at the replies; it is what a new phone starts with, as T3's. */
enum class AloudProvider(val wire: String, val label: String, val isCloud: Boolean = false) {
    Off("off", "Off"),
    Phone("system", "System voices"),
    Local("local", "Local model"),
    Grok("xai", "Grok TTS", true),
    OpenRouter("openrouter", "OpenRouter", true),
    ElevenLabs("elevenlabs", "ElevenLabs", true),
}

/** How replies are read aloud. Empty [model] and [voice]: the provider's own. */
@Immutable
data class AloudChoices(
    val provider: AloudProvider = AloudProvider.Off,
    val environmentId: String = "",
    val model: String = "",
    val voice: String = "",
    val speed: Float = 1f,
    val language: String = "auto",
    val skipsCode: Boolean = true,
    val inBackground: Boolean = true,
) {
    val isOn: Boolean get() = provider != AloudProvider.Off
    val needsMachine: Boolean get() = isOn && provider != AloudProvider.Phone

    fun encode(): String = if (this == AloudChoices()) "" else buildJsonObject {
        put("provider", provider.wire)
        put("environmentId", environmentId)
        put("model", model)
        put("voice", voice)
        put("speed", speed)
        put("language", language)
        put("skipCodeBlocks", skipsCode)
        put("backgroundPlayback", inBackground)
    }.toString()

    companion object {
        val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f)

        fun decode(text: String): AloudChoices {
            val o = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return AloudChoices()
            return AloudChoices(
                AloudProvider.entries.firstOrNull { it.wire == o.text("provider") } ?: AloudProvider.Off, o.words("environmentId"), o.words("model"), o.words("voice"),
                o.double("speed")?.toFloat()?.coerceIn(0.7f, 1.5f) ?: 1f, o.words("language").ifEmpty { "auto" }, o.maybe("skipCodeBlocks") ?: true, o.maybe("backgroundPlayback") ?: true,
            )
        }
    }
}

/** A voice model of a provider. [state] is empty where nothing has to be downloaded. */
@Immutable
internal data class VoiceModel(val id: String, val name: String, val voices: List<Pair<String, String>>, val state: String, val bytes: Long, val done: Long, val paces: Boolean?, val isGood: Boolean) {
    val isBusy: Boolean get() = state == "downloading" || state == "verifying"
    val isReady: Boolean get() = state.isEmpty() || state == "installed"
}

/** What a machine can read with one provider. [paces]: it speaks at the speed it is asked for; else the player does. */
@Immutable
internal data class VoiceCatalog(val start: String, val keyOf: String, val hasModels: Boolean, val hasVoices: Boolean, val paces: Boolean, val error: String, val models: List<VoiceModel>) {
    fun modelOf(choice: String): String = choice.ifEmpty { start }
    fun paces(model: String): Boolean = models.firstOrNull { it.id == model }?.paces ?: paces

    companion object {
        fun read(o: JsonElement) = VoiceCatalog(
            o.words("defaultModel"), o.words("apiKeyProvider"), o.flag("supportsModelSelection"), o.flag("supportsVoiceSelection"), o.flag("speedAppliedByProvider"), o.words("error"),
            o.list("models").map { m ->
                val names = (m as? JsonObject)?.get("voiceNames").fields
                val install = (m as? JsonObject)?.get("install")
                VoiceModel(
                    m.words("id"), m.words("name"), m.texts("voices").map { it to (names[it].asText ?: it) }, install.words("state"), install.long("size") ?: 0, install.long("downloaded") ?: 0,
                    m.maybe("speedAppliedByProvider"), m.flag("recommended"),
                )
            },
        )
    }
}

/** Why nothing is read, in T3's words. */
internal fun aloudTrouble(answer: Answer, provider: AloudProvider, machine: String): String {
    val name = provider.label
    return when ((answer as? Answer.Refused)?.error.text("reason")) {
        "missing-key" -> "Add your $name API key in Settings, Voice."
        "unreadable-key" -> "Unlock the API key vault on $machine. No text was sent to $name."
        "key-changed" -> "The $name API key changed. Start reading again."
        "rejected-key" -> "$name rejected the API key. Check its permissions and billing."
        "rate-limit" -> "$name reached a usage limit. Try again later."
        "model-unavailable" -> "Choose an available $name speech model in Settings, Voice."
        "missing-model" -> "Download a local speech model in Settings, Voice."
        "unavailable" -> "$name could not generate speech. Try again later."
        else -> answer.trouble(machine) ?: "Could not read aloud"
    }
}
