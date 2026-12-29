// The model follows T3 Code apps/mobile/src/features/settings/VoiceModelSection.tsx and packages/client-runtime/src/voice-input/environment.ts
// at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.double
import dev.terncode.calls.fields
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.texts
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put

@Immutable
data class SpeechModel(val id: String, val name: String, val about: String, val bytes: Long, val state: String, val done: Long, val isActive: Boolean, val isGood: Boolean, val languages: Int = 0, val score: SpeechScore? = null) {
    val isBusy: Boolean get() = state == "downloading" || state == "verifying"
}

/** How good a model was measured to be: of [language] a [grade] and how many words were wrong; the [seconds] it takes for 30. */
@Immutable
data class SpeechScore(val language: String, val grade: String, val errorPercent: Double, val seconds: Double?) {
    companion object {
        /** In the phone's language, else in the model's first one that was measured. */
        internal fun read(model: JsonElement, language: String = Locale.getDefault().language): SpeechScore? {
            val o = model.at("benchmark") ?: return null
            val all = o.at("accuracy").fields
            val code = (listOf(language) + model.texts("languages")).firstOrNull { it in all } ?: all.keys.firstOrNull() ?: return null
            // An older machine says one number, a newer one each for the processor and for what is faster.
            val seconds = o.at("secondsPer30s", "accelerated").let { (it as? JsonPrimitive)?.doubleOrNull } ?: o.double("secondsPer30s")
            return SpeechScore(code, all[code].words("grade"), all[code].double("errorPercent") ?: return null, seconds)
        }
    }
}

/** What the user chose, for the screens: set by the app. */
object VoiceChoices {
    /** The composer has a microphone (T3 `dictationEnabled`). */
    var dictates by mutableStateOf(true)

    /** Replies have a button that reads them aloud. */
    var readsAloud by mutableStateOf(false)
}

/** What a machine can do with speech itself. [model] is empty while it has none; [memory]: `loaded`, `unloaded`, `busy`, or null where it does not say. */
@Immutable
internal data class MachineSpeech(val isPossible: Boolean, val why: String = "", val model: String = "", val memory: String? = null)

/** What machines have for speech. Main thread. */
@Stable
class VoiceSettings(private val scope: CoroutineScope, val machines: List<MachineCalls>, private val tell: (String) -> Unit) {
    private val speech = mutableStateMapOf<String, MachineSpeech>()
    private val models = mutableStateMapOf<String, List<SpeechModel>>()
    private val keys = mutableStateMapOf<String, Set<String>>()
    private val scored = HashSet<String>()
    internal var isUnloading by mutableStateOf(false)
        private set

    internal fun speechOf(id: String): MachineSpeech? = speech[id]
    fun modelsOf(id: String): List<SpeechModel> = models[id].orEmpty()
    fun keysOf(id: String): Set<String> = keys[id].orEmpty()
    internal fun machine(id: String) = machines.firstOrNull { it.environmentId == id }

    /** It passes recordings on to a company. */
    internal fun hasCloud(m: MachineCalls): Boolean = m.config.value.at("environment", "capabilities").flag("cloudVoiceTranscription") || keysOf(m.environmentId).any { it in CLOUDS }

    internal fun mayManage(m: MachineCalls): Boolean = m.grants.value.grants("settings:write")

    fun load() = machines.forEach { m ->
        scope.launch { if (check(m)) take(m, m.http(if (scored.add(m.environmentId)) "api/voice/models?benchmarks=1" else "api/voice/models", null)) }
        scope.launch { m.http("api/voice/cloud/keys", null).value?.let { k -> keys[m.environmentId] = (CLOUDS.keys + VOICES_ONLY).filterTo(LinkedHashSet()) { k.flag(it) } } }
    }

    /** Asks for the status alone. */
    internal suspend fun check(m: MachineCalls): Boolean {
        val answer = m.http("api/voice/status", null)
        val now = speechOf(answer, m.name)
        // A machine that does not answer once is not one that cannot.
        if (answer is Answer.None && speech[m.environmentId]?.isPossible == true) return true
        speech[m.environmentId] = now
        return now.isPossible
    }

    private fun take(m: MachineCalls, answer: Answer, what: String = "") {
        val json = answer.value ?: return whyNot(answer, what, m.name)?.let(tell).let { }
        // The scores are asked for once: they do not change, and the list is asked for every second while a model comes.
        val before = modelsOf(m.environmentId).associate { it.id to it.score }
        models[m.environmentId] = json.list("models").map {
            SpeechModel(it.words("id"), it.words("name"), it.words("description"), it.long("size") ?: 0, it.words("state"), it.long("downloaded") ?: 0, it.flag("active"), it.flag("recommended"), it.list("languages").size, SpeechScore.read(it) ?: before[it.words("id")])
        }
    }

    private fun model(id: String, what: String, model: SpeechModel, millis: Long = 30_000) {
        val m = machine(id) ?: return
        scope.launch {
            take(m, m.http("api/voice/models/$what", buildJsonObject { put("modelId", model.id) }, millis), what)
            load()
        }
    }

    fun use(id: String, s: SpeechModel) = model(id, "select", s)
    fun remove(id: String, s: SpeechModel) = model(id, "remove", s)
    fun cancel(id: String, s: SpeechModel) = model(id, "cancel", s)

    fun download(id: String, s: SpeechModel) {
        models[id] = modelsOf(id).map { if (it.id == s.id) it.copy(state = "downloading") else it }
        model(id, "download", s, HOURS)
    }

    /** The model leaves the machine's memory. It stays installed and is loaded again by the next recording. */
    internal fun unload(m: MachineCalls) {
        if (isUnloading) return
        isUnloading = true
        scope.launch {
            m.http("api/voice/models/unload", buildJsonObject { }).trouble(m.name)?.let(tell)
            check(m)
            isUnloading = false
        }
    }

    /** While something is on its way. */
    suspend fun follow(id: String) {
        val m = machine(id) ?: return
        while (modelsOf(id).any { it.isBusy }) {
            delay(1_000)
            take(m, m.http("api/voice/models", null))
        }
    }

    fun setKey(id: String, provider: String, key: String?, then: () -> Unit = {}) {
        val m = machine(id) ?: return
        scope.launch {
            val answer = m.http("api/voice/cloud/$provider/key", buildJsonObject { if (key == null) put("key", JsonNull) else put("key", key) })
            answer.trouble(m.name)?.let { return@launch tell(it) }
            load()
            then()
        }
    }

    suspend fun cloudModels(id: String): List<Pair<String, String>> {
        val m = machine(id) ?: return emptyList()
        val answer = m.http("api/voice/cloud/openrouter/models", null)
        answer.trouble(m.name)?.let(tell)
        return answer.value.list("models").map { it.words("id") to it.words("name") }
    }

    companion object {
        val CLOUDS = linkedMapOf("openai" to "OpenAI", "xai" to "xAI Grok Voice", "openrouter" to "OpenRouter")
        private const val HOURS = 3_600_000L

        /** It reads aloud and turns nothing into text. */
        private const val VOICES_ONLY = "elevenlabs"

        internal fun speechOf(answer: Answer, name: String): MachineSpeech {
            val s: JsonElement = answer.value ?: return MachineSpeech(false, answer.trouble(name).orEmpty())
            if (!s.flag("supported")) return MachineSpeech(false, s.words("reason").ifEmpty { "Transcription unavailable" })
            return MachineSpeech(true, model = if (s.text("state") == "missing-model") "" else s.words("model"), memory = s.text("modelLoadState"))
        }

        /** Why a model was not changed (T3 `isSpeechModelBusyError`, `speechModelDownloadErrorDetail`). */
        internal fun whyNot(answer: Answer, what: String, name: String): String? {
            val no = answer as? Answer.Refused ?: return answer.trouble(name)
            if (no.error.text("reason") == "speech_busy") return "Only one model can be downloaded or changed at a time. Wait for the current one to finish, then try again."
            if (what != "download") return no.words
            return no.error.text("detail")?.trim()?.ifEmpty { null } ?: "Could not download the model. Check the connection and disk space of $name."
        }
    }
}
