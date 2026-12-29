// Follows T3 Code apps/mobile/src/features/settings/SettingsVoiceRouteScreen.tsx and VoiceModelSection.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import java.util.Locale
import kotlinx.coroutines.delay

internal val Languages = listOf("auto", "en", "de", "es", "fr", "it", "pt", "nl", "pl", "ru", "uk", "tr", "hy", "ar", "hi", "ja", "ko", "zh")

/** With what the chosen machine turns speech into text. [more]: the microphones and reading aloud. */
@Composable
fun VoiceAdvancedPage(theme: Theme, model: VoiceSettings, route: Route, language: String, overlays: Overlays, onRoute: (Route) -> Unit, onLanguage: (String) -> Unit, onBack: () -> Unit, more: LazyListScope.() -> Unit = {}) {
    LaunchedEffect(model) { model.load() }
    val m = route.environmentId?.let(model::machine)
    if (m != null) Watching(model, m)
    Page(theme, "Advanced", onBack) {
        item("language") {
            CardGroup(theme, Modifier.padding(top = 8.dp)) {
                ListRow(theme, "Language", onClick = { overlays.choose("Language", Languages.map { Choice(it, nameOf(it), selected = it == language) }) { onLanguage(it) } }) { OpensEnd(theme, nameOf(language)) }
            }
        }
        if (m == null) item("none") { PageWords(theme, "Models and cloud providers belong to an environment. Choose one under Transcribe on to manage them.") }
        else {
            models(theme, model, m, route, overlays, onRoute)
            item("memory") { Memory(theme, model, m) }
            if (model.hasCloud(m)) item("cloud") { Clouds(theme, model, m, route, overlays, onRoute) }
        }
        more()
    }
}

@Composable
private fun Watching(model: VoiceSettings, m: MachineCalls) {
    val isBusy = model.modelsOf(m.environmentId).any { it.isBusy }
    LaunchedEffect(m, isBusy) { model.follow(m.environmentId) }
    // Memory changes on the machine while this is open. A machine that does not say is not asked.
    val tracked = model.speechOf(m.environmentId)?.memory != null && LocalWindowInfo.current.isWindowFocused && !isBusy
    if (tracked) LaunchedEffect(m) {
        while (true) {
            delay(2_000)
            model.check(m)
        }
    }
}

private fun LazyListScope.models(theme: Theme, model: VoiceSettings, m: MachineCalls, route: Route, overlays: Overlays, onRoute: (Route) -> Unit) = item("models") {
    val id = m.environmentId
    val speech = model.speechOf(id)
    val all = model.modelsOf(id)
    SectionHeader(theme, "Models on ${m.name}", place = HeaderPlace.Group)
    CardGroup(theme) {
        if (all.isEmpty()) ListRow(theme, "Local model", sub = if (speech == null || speech.isPossible) "Checking…" else speech.why) { }
        all.forEachIndexed { i, s ->
            TallRow(theme, s.name, aboutOf(s), if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, onClick = if (!model.mayManage(m)) null else ({ menu(model, overlays, m, s, route, onRoute) })) { Picked(theme, s.isActive && route is Route.Machine) }
        }
    }
    if (all.isNotEmpty() && !model.mayManage(m)) PageWords(theme, "This phone may not change the models of ${m.name}.")
}

private fun aboutOf(s: SpeechModel): String {
    val state = when {
        s.state == "verifying" -> "verifying"
        s.isBusy -> "${if (s.bytes > 0) s.done * 100 / s.bytes else 0}% downloaded"
        s.isActive -> "in use"
        s.state == "installed" -> "installed"
        s.isGood -> "recommended"
        else -> null
    }
    val score = s.score?.let { listOfNotNull("${nameOf(it.language)} ${it.grade} (${few(it.errorPercent)}% error)", it.seconds?.let { n -> "${few(n)} s for 30 s" }) }.orEmpty()
    return listOf(score.joinToString(" · "), listOfNotNull(sizeOf(s.bytes), if (s.languages > 1) "${s.languages} languages" else null, state).joinToString(" · "), s.about).filter { it.isNotEmpty() }.joinToString("\n")
}

/** Frees the loaded model; it stays installed. Only where the machine says whether one is loaded. */
@Composable
private fun Memory(theme: Theme, model: VoiceSettings, m: MachineCalls) {
    val memory = model.speechOf(m.environmentId)?.memory ?: return
    val can = memory == "loaded" && !model.isUnloading && model.mayManage(m)
    val words = when (memory) {
        "busy" -> "The speech engine is busy."
        "unloaded" -> "No speech model is loaded."
        else -> "The model reloads the next time you transcribe."
    }
    SectionHeader(theme, "Model memory", place = HeaderPlace.Group)
    CardGroup(theme) { ListRow(theme, "Unload now", sub = words, onClick = if (can) ({ model.unload(m) }) else null) { } }
}

@Composable
private fun Clouds(theme: Theme, model: VoiceSettings, m: MachineCalls, route: Route, overlays: Overlays, onRoute: (Route) -> Unit) {
    val now = route as? Route.Cloud
    SectionHeader(theme, "Cloud provider", place = HeaderPlace.Group)
    CardGroup(theme) {
        VoiceSettings.CLOUDS.entries.forEachIndexed { i, (p, name) ->
            val has = p in model.keysOf(m.environmentId)
            val on = now?.provider == p
            ListRow(theme, name, if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.Cloud, if (on && now!!.model.isNotEmpty()) now.model else if (has) "A key is saved on ${m.name}" else "Needs a key", { useCloud(model, overlays, m, p, onRoute) }) {
                Picked(theme, on)
                if (has && model.mayManage(m)) IconButton(theme, Icons.Close, "Remove the $name key") { overlays.confirm("Remove the $name key?", "It is deleted on ${m.name}.", "Remove") { model.setKey(m.environmentId, p, null) } }
            }
        }
    }
}

/** At most two places. */
private fun few(n: Double) = java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols(Locale.ENGLISH)).format(n)

internal fun nameOf(code: String) = if (code == "auto" || code.isEmpty()) "As you speak" else Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)

internal fun sizeOf(n: Long): String = if (n >= 1 shl 30) "%.1f GB".format(Locale.ENGLISH, n / 1073741824.0) else "${n / 1048576} MB"

private fun menu(model: VoiceSettings, overlays: Overlays, m: MachineCalls, s: SpeechModel, route: Route, onRoute: (Route) -> Unit) {
    val id = m.environmentId
    val all = buildList<Choice<() -> Unit>> {
        when {
            s.isBusy -> add(Choice({ model.cancel(id, s) }, "Stop the download", icon = Icons.Close))
            s.state == "installed" -> {
                // Whoever sends recordings to a company through this machine comes back to its own model by this.
                if (!s.isActive || route !is Route.Machine) add(Choice({
                    if (!s.isActive) model.use(id, s)
                    onRoute(Route.Machine(id))
                }, "Use it", icon = Icons.Check))
                add(Choice({ overlays.confirm("Remove ${s.name}?", "${sizeOf(s.bytes)} on ${m.name} become free.", "Remove") { model.remove(id, s) } }, "Remove", icon = Icons.Trash, danger = true))
            }
            else -> add(Choice({ model.download(id, s) }, "Download and use", "${m.name} downloads ${sizeOf(s.bytes)}", Icons.ArrowDown))
        }
    }
    overlays.choose(s.name, all, find = false) { it() }
}
