// Follows T3 Code apps/mobile/src/features/settings/SettingsVoiceRouteScreen.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme

internal val Route.environmentId: String? get() = (this as? Route.Machine)?.environmentId ?: (this as? Route.Cloud)?.environmentId

/** Whether and where speech becomes text. The rest is behind Advanced. */
@Composable
fun VoicePage(theme: Theme, model: VoiceSettings, route: Route, overlays: Overlays, dictates: Boolean, onDictates: (Boolean) -> Unit, raw: Boolean, onRaw: (Boolean) -> Unit, onRoute: (Route) -> Unit, onAdvanced: () -> Unit, onBack: () -> Unit) {
    LaunchedEffect(model) { model.load() }
    Page(theme, "Voice", onBack) {
        item("on") {
            CardGroup(theme, Modifier.padding(top = 8.dp)) {
                TallRow(theme, "Enable dictation", "What you say is put into the message as text, never sent by itself", onClick = { onDictates(!dictates) }) { Toggle(theme, dictates, "Enable dictation") { onDictates(it) } }
                TallRow(theme, "Raw audio", "Attach a recording instead of transcribing it when the model supports audio", Modifier.divider(theme, 16.dp), onClick = { onRaw(!raw) }) { Toggle(theme, raw, "Raw audio") { onRaw(it) } }
            }
        }
        item("where") {
            SectionHeader(theme, "Transcribe on", place = HeaderPlace.Group)
            CardGroup(theme) {
                ListRow(theme, "This phone", icon = Icons.Phone, sub = "By the phone's own speech service", onClick = { onRoute(Route.Phone) }) { Picked(theme, route == Route.Phone) }
                for (m in model.machines) Place(theme, model, m, route, overlays, onRoute)
                if (route.environmentId != null && model.machine(route.environmentId!!) == null) ListRow(theme, "Previously selected environment", Modifier.divider(theme, 48.dp), Icons.Laptop, "No longer paired") { Picked(theme, true) }
            }
        }
        item("status") { Status(theme, model, route) }
        item("microphone") { Microphone(theme) }
        item("more") {
            CardGroup(theme, Modifier.padding(top = 14.dp)) { ListRow(theme, "Advanced", icon = Icons.Gear, sub = "Language, models, microphones, read aloud", onClick = onAdvanced) { OpensEnd(theme) } }
        }
    }
}

@Composable
private fun Place(theme: Theme, model: VoiceSettings, m: MachineCalls, route: Route, overlays: Overlays, onRoute: (Route) -> Unit) {
    val online by m.online.collectAsState()
    val speech = model.speechOf(m.environmentId)
    val cloud = model.hasCloud(m)
    val chosen = route.environmentId == m.environmentId
    val sub = when {
        !online -> "Not connected"
        speech == null -> "Checking…"
        !speech.isPossible && !cloud -> speech.why
        else -> "Finished recordings are sent there"
    }
    val tap: (() -> Unit)? = if (chosen || !online || speech == null || !speech.isPossible && !cloud) null else ({
        if (!speech.isPossible) providers(model, overlays, m, onRoute)
        else overlays.confirm("Send microphone audio to ${m.name}?", "Finished recordings are sent to ${m.name}, which turns them into text. You can switch back to this phone at any time.", "Use environment", danger = false) { onRoute(Route.Machine(m.environmentId)) }
    })
    ListRow(theme, m.name, Modifier.divider(theme, 48.dp), Icons.Laptop, sub, tap) { Picked(theme, chosen) }
}

@Composable
private fun Status(theme: Theme, model: VoiceSettings, route: Route) {
    val context = LocalContext.current
    val phone = remember { SpeechRecognizer.isRecognitionAvailable(context) || Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }
    val (title, words) = when (route) {
        Route.Phone -> "On-device transcription" to if (phone) "Ready" else "Not available on this device"
        is Route.Machine -> {
            val s = model.speechOf(route.environmentId)
            if (s != null && s.isPossible && s.model.isNotEmpty()) s.model to "Ready"
            else "Local model" to (if (s == null) "Checking…" else if (s.isPossible) "No model installed. Choose one under Advanced." else s.why)
        }
        is Route.Cloud -> VoiceSettings.CLOUDS[route.provider].orEmpty().ifEmpty { route.provider } to route.model.ifEmpty { "Its own model" }
    }
    CardGroup(theme, Modifier.padding(top = 14.dp)) { ListRow(theme, title, sub = words) { } }
    if (route == Route.Phone && !phone) PageWords(theme, "This phone has no speech service. Your keyboard's voice typing is separate. An environment can do it instead.")
}

/** Only while the microphone is not allowed. */
@Composable
private fun Microphone(theme: Theme) {
    val context = LocalContext.current
    // The user may come back from the phone's settings.
    val isFront = LocalWindowInfo.current.isWindowFocused
    var isDenied by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(0) }
    val allowed = remember(isFront, asked) { context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        isDenied = !ok
        asked++
    }
    if (allowed) return
    SectionHeader(theme, "Microphone access", place = HeaderPlace.Group)
    CardGroup(theme) {
        ListRow(theme, if (isDenied) "Open the phone's settings" else "Allow microphone access", icon = Icons.Mic, onClick = { if (isDenied) settings(context) else ask.launch(Manifest.permission.RECORD_AUDIO) }) { OpensEnd(theme) }
    }
    PageWords(theme, if (isDenied) "Turn on the microphone for this app there to use voice input." else "Allow microphone access to record.")
}

private fun settings(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) }
}

@Composable
internal fun Picked(theme: Theme, on: Boolean) {
    if (on) Icon(Icons.Check, theme.accent.text, size = 18.dp)
}

/** The companies that [m] may pass recordings on to. One without a key asks for it. */
private fun providers(model: VoiceSettings, overlays: Overlays, m: MachineCalls, onRoute: (Route) -> Unit) {
    val keys = model.keysOf(m.environmentId)
    overlays.choose("Cloud provider", VoiceSettings.CLOUDS.map { (p, name) -> Choice(p, name, if (p in keys) "A key is saved on ${m.name}" else "Needs a key", Icons.Cloud) }) { useCloud(model, overlays, m, it, onRoute) }
}

internal fun useCloud(model: VoiceSettings, overlays: Overlays, m: MachineCalls, provider: String, onRoute: (Route) -> Unit) {
    val name = VoiceSettings.CLOUDS.getValue(provider)
    if (provider !in model.keysOf(m.environmentId)) return key(model, overlays, m, provider) { useCloud(model, overlays, m, provider, onRoute) }
    fun use(id: String) = overlays.confirm("Use $name for dictation?", "What you say goes through ${m.name} to $name, and is billed to the key that is saved there.", "Use $name", danger = false) { onRoute(Route.Cloud(m.environmentId, provider, id)) }
    if (provider != "openrouter") return use("")
    overlays.launch { overlays.choose("Model", model.cloudModels(m.environmentId).map { (id, n) -> Choice(id, n, id) }, find = true, empty = "No model came") { use(it) } }
}

private fun key(model: VoiceSettings, overlays: Overlays, m: MachineCalls, provider: String, then: () -> Unit) =
    overlays.ask("${VoiceSettings.CLOUDS.getValue(provider)} key", "API key", "Save on ${m.name}", about = "Whoever may dictate through ${m.name} can use it, at the cost of its owner.", hidden = true) {
        model.setKey(m.environmentId, provider, it) { if (provider in model.keysOf(m.environmentId)) then() }
    }
