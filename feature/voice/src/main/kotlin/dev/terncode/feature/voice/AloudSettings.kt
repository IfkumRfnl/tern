// Follows T3 Code apps/mobile/src/features/settings/ReadAloudSection.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.value
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What machines can read with. Main thread. */
@Stable
class AloudModels(private val scope: CoroutineScope, private val tell: (String) -> Unit) {
    private val catalogs = mutableStateMapOf<String, VoiceCatalog>()
    private val troubles = mutableStateMapOf<String, String>()

    private fun key(m: MachineCalls, p: AloudProvider) = "${m.environmentId} ${p.wire}"
    internal fun of(m: MachineCalls, p: AloudProvider): VoiceCatalog? = catalogs[key(m, p)]
    internal fun trouble(m: MachineCalls, p: AloudProvider): String? = troubles[key(m, p)]

    internal suspend fun load(m: MachineCalls, p: AloudProvider) = take(m, p, m.http("api/voice/synthesis/${p.wire}/models", null))

    private fun take(m: MachineCalls, p: AloudProvider, answer: Answer) {
        val o = answer.value
        if (o == null) troubles[key(m, p)] = aloudTrouble(answer, p, m.name) else {
            troubles.remove(key(m, p))
            catalogs[key(m, p)] = VoiceCatalog.read(o)
        }
    }

    /** `download`, `cancel` or `remove`, of a model that runs on the machine. */
    internal fun model(m: MachineCalls, what: String, id: String) = scope.launch {
        val p = AloudProvider.Local
        if (what == "download") of(m, p)?.let { c -> catalogs[key(m, p)] = c.copy(models = c.models.map { if (it.id == id) it.copy(state = "downloading") else it }) }
        val answer = m.http("api/voice/synthesis/local/models/$what", buildJsonObject { put("modelId", id) }, if (what == "download") HOURS else 30_000)
        if (answer is Answer.Given) take(m, p, answer) else {
            tell(aloudTrouble(answer, p, m.name))
            load(m, p)
        }
    }

    private companion object {
        const val HOURS = 3_600_000L
    }
}

/** Who reads replies aloud, and how. [preview] is null until it is first asked for; [aloud] makes the reader. */
@Composable
fun AloudSection(theme: Theme, model: AloudModels, voice: VoiceSettings, overlays: Overlays, choices: AloudChoices, reading: ReadAloud?, aloud: () -> ReadAloud?, onChange: (AloudChoices) -> Unit) = Column {
    fun change(c: AloudChoices) {
        reading?.stop()
        onChange(c)
    }
    DisposableEffect(reading) { onDispose { reading?.left(ReadAloud.PREVIEW) } }
    val m = if (choices.needsMachine) voice.machine(choices.environmentId) else null
    if (m != null) Watching(model, m, choices.provider)
    val catalog = m?.let { model.of(it, choices.provider) }
    SectionHeader(theme, "Read aloud", place = HeaderPlace.Group)
    CardGroup(theme) {
        ListRow(theme, "Speech provider", sub = m?.name ?: if (choices.needsMachine) "The environment is no longer paired" else null, onClick = { provider(voice, overlays, choices, ::change) }) { OpensEnd(theme, choices.provider.label) }
        if (!choices.isOn) return@CardGroup
        val line = Modifier.divider(theme, 16.dp)
        if (m != null) OfMachine(theme, model, voice, overlays, m, catalog, choices, line, ::change)
        else if (choices.provider == AloudProvider.Phone) PhoneVoices(theme, overlays, choices, line, ::change)
        ListRow(theme, "Speed", line, onClick = { overlays.choose("Speed", AloudChoices.SPEEDS.map { Choice(it, speedWords(it), selected = it == choices.speed) }) { change(choices.copy(speed = it)) } }) { OpensEnd(theme, speedWords(choices.speed)) }
        ListRow(theme, "Background playback", line, sub = "Go on when the app is not in front", onClick = { change(choices.copy(inBackground = !choices.inBackground)) }) { Toggle(theme, choices.inBackground, "Background playback") { change(choices.copy(inBackground = it)) } }
        ListRow(theme, "Skip code blocks", line, onClick = { change(choices.copy(skipsCode = !choices.skipsCode)) }) { Toggle(theme, choices.skipsCode, "Skip code blocks") { change(choices.copy(skipsCode = it)) } }
        val plays = reading?.now?.place == ReadAloud.PREVIEW
        ListRow(theme, if (plays) "Stop preview" else "Play preview", line, if (plays) Icons.Stop else Icons.Play, onClick = {
            aloud()?.let { if (plays) it.stop() else it.start(ReadAloud.PREVIEW, ReadAloud.PREVIEW, ReadAloud.PREVIEW_WORDS, choices) }
        })
    }
    PageWords(
        theme,
        when {
            !choices.isOn -> "Adds a button to every reply that reads it aloud."
            choices.provider.isCloud -> "${choices.provider.label} gets the text of the replies you play, through the environment. Playback stops when you leave the thread."
            else -> "Playback stops when you leave the thread."
        },
    )
}

@Composable
private fun Watching(model: AloudModels, m: MachineCalls, p: AloudProvider) {
    val isBusy = model.of(m, p)?.models.orEmpty().any { it.isBusy }
    LaunchedEffect(model, m, p, isBusy) {
        model.load(m, p)
        while (isBusy) {
            delay(1_000)
            model.load(m, p)
        }
    }
}

@Composable
private fun OfMachine(theme: Theme, model: AloudModels, voice: VoiceSettings, overlays: Overlays, m: MachineCalls, catalog: VoiceCatalog?, c: AloudChoices, line: Modifier, change: (AloudChoices) -> Unit) {
    val trouble = model.trouble(m, c.provider) ?: catalog?.error.orEmpty()
    if (c.provider.isCloud) {
        val by = catalog?.keyOf.orEmpty().ifEmpty { c.provider.wire }
        val has = by in voice.keysOf(m.environmentId)
        ListRow(theme, "API key", line, sub = if (has) "Saved on ${m.name}, shared with dictation" else "Needed on ${m.name}", onClick = if (!voice.mayManage(m)) null else ({
            overlays.ask("${c.provider.label} key", "API key", "Save on ${m.name}", about = "Whoever may dictate or read aloud through ${m.name} can use it, at the cost of its owner.", hidden = true) { key -> voice.setKey(m.environmentId, by, key) { overlays.launch { model.load(m, c.provider) } } }
        })) { if (has && voice.mayManage(m)) IconButton(theme, Icons.Close, "Remove the key") { overlays.confirm("Remove the ${c.provider.label} key?", "It is deleted on ${m.name}, for dictation too.", "Remove") { voice.setKey(m.environmentId, by, null) } } else OpensEnd(theme) }
    }
    if (trouble.isNotEmpty()) PageWords(theme, trouble, line, bad = true)
    if (catalog == null) {
        if (trouble.isEmpty()) ListRow(theme, "Model", line, sub = "Checking…")
        return
    }
    val now = catalog.models.firstOrNull { it.id == catalog.modelOf(c.model) }
    if (c.provider == AloudProvider.Local) for (v in catalog.models) {
        ListRow(theme, v.name, line, sub = aboutOf(v), onClick = { local(model, voice, overlays, m, v, c, change) }) { Picked(theme, v.isReady && v.id == now?.id) }
    } else if (catalog.hasModels && catalog.models.isNotEmpty()) ListRow(theme, "Model", line, onClick = {
        overlays.choose("Model", catalog.models.map { Choice(it.id, it.name, selected = it.id == now?.id) }) { change(c.copy(model = it, voice = "")) }
    }) { OpensEnd(theme, now?.name ?: catalog.modelOf(c.model)) }
    val voices = now?.voices.orEmpty()
    if (catalog.hasVoices && voices.isNotEmpty()) ListRow(theme, "Voice", line, onClick = {
        overlays.choose("Voice", listOf(Choice("", "Default", selected = c.voice.isEmpty())) + voices.map { (id, name) -> Choice(id, name, selected = id == c.voice) }) { change(c.copy(voice = it)) }
    }) { OpensEnd(theme, voices.firstOrNull { it.first == c.voice }?.second ?: "Default") }
}

private fun aboutOf(v: VoiceModel): String = listOfNotNull(
    if (v.bytes > 0) sizeOf(v.bytes) else null,
    when {
        v.state == "verifying" -> "verifying"
        v.isBusy -> "${if (v.bytes > 0) v.done * 100 / v.bytes else 0}% downloaded"
        v.state == "installed" -> "installed"
        v.isGood -> "recommended"
        else -> null
    },
).joinToString(" · ")

private fun local(model: AloudModels, voice: VoiceSettings, overlays: Overlays, m: MachineCalls, v: VoiceModel, c: AloudChoices, change: (AloudChoices) -> Unit) {
    val may = voice.mayManage(m)
    val all = buildList<Choice<() -> Unit>> {
        if (v.isReady) add(Choice({ change(c.copy(model = v.id, voice = "")) }, "Use it", icon = Icons.Check))
        if (may && v.isBusy) add(Choice({ model.model(m, "cancel", v.id) }, "Stop the download", icon = Icons.Close))
        if (may && v.state == "downloadable") add(Choice({
            change(c.copy(model = v.id, voice = ""))
            model.model(m, "download", v.id)
        }, "Download and use", "${m.name} downloads ${sizeOf(v.bytes)}", Icons.ArrowDown))
        if (may && v.state == "installed") add(Choice({ overlays.confirm("Remove ${v.name}?", "${sizeOf(v.bytes)} on ${m.name} become free.", "Remove") { model.model(m, "remove", v.id) } }, "Remove", icon = Icons.Trash, danger = true))
    }
    if (all.isEmpty()) overlays.toast("This phone may not change the models of ${m.name}") else overlays.choose(v.name, all, find = false) { it() }
}

/** The phone is asked for its voices only when somebody wants to choose one. */
@Composable
private fun PhoneVoices(theme: Theme, overlays: Overlays, c: AloudChoices, line: Modifier, change: (AloudChoices) -> Unit) {
    val context = LocalContext.current
    var isAsking by remember { mutableStateOf(false) }
    ListRow(theme, "Language", line, onClick = { overlays.choose("Language", Languages.map { Choice(it, aloudLanguage(it), selected = it == c.language) }) { change(c.copy(language = it, voice = "")) } }) { OpensEnd(theme, aloudLanguage(c.language)) }
    ListRow(theme, "Voice", line, sub = if (isAsking) "Asking the phone…" else null, onClick = {
        if (isAsking) return@ListRow
        isAsking = true
        PhoneReader.voices(context) { all ->
            isAsking = false
            if (all == null) return@voices overlays.toast("This phone has no voices to read with")
            val shown = all.filter { c.language == "auto" || it.locale.language == c.language }
            overlays.choose("Voice", listOf(Choice("", "Default", selected = c.voice.isEmpty())) + shown.map { Choice(it.name, it.locale.displayName, it.name + if (it.isNetworkConnectionRequired) ", needs the internet" else "", selected = it.name == c.voice) }, find = shown.size > 8) { change(c.copy(voice = it)) }
        }
    }) { OpensEnd(theme, c.voice.ifEmpty { "Default" }) }
}

private fun aloudLanguage(code: String) = if (code == "auto") "As the reply" else nameOf(code)

private fun provider(voice: VoiceSettings, overlays: Overlays, c: AloudChoices, change: (AloudChoices) -> Unit) {
    val all = AloudProvider.entries.filter { it.ordinal <= AloudProvider.Phone.ordinal || voice.machines.isNotEmpty() }
    fun use(p: AloudProvider, m: MachineCalls) {
        val next = c.copy(provider = p, environmentId = m.environmentId, model = "", voice = "")
        if (!p.isCloud) change(next)
        else overlays.confirm("Read replies aloud with ${p.label}?", "Replies you play are sent to ${p.label} through ${m.name}, which bills its API key. The key is shared with dictation.", "Use ${p.label}", danger = false) { change(next) }
    }
    overlays.choose("Speech provider", all.map {
        Choice(it, it.label, when (it) { AloudProvider.Off -> null; AloudProvider.Phone -> "On this phone"; AloudProvider.Local -> "On an environment"; else -> "Cloud, through an environment" }, selected = it == c.provider)
    }) { p ->
        val there = voice.machines.filter { it.online.value }
        when {
            p == AloudProvider.Off || p == AloudProvider.Phone -> change(c.copy(provider = p, environmentId = "", model = "", voice = ""))
            there.isEmpty() -> overlays.toast("No environment is connected")
            there.size == 1 -> use(p, there[0])
            else -> overlays.choose("${p.label} on", there.map { Choice(it, it.name, icon = Icons.Laptop) }) { use(p, it) }
        }
    }
}
