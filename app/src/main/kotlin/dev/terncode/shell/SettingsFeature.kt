package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.BuildConfig
import dev.terncode.calls.MachineCalls
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.account.AccountState
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.rows.ThreadRowsPage
import dev.terncode.feature.settings.AboutPage
import dev.terncode.feature.settings.AccessPage
import dev.terncode.feature.settings.AllowedTools
import dev.terncode.feature.settings.AppCrash
import dev.terncode.feature.settings.AppearancePage
import dev.terncode.feature.settings.ArchivePage
import dev.terncode.feature.settings.ConversationPage
import dev.terncode.feature.settings.DiagnosticsPage
import dev.terncode.feature.settings.GeneralPage
import dev.terncode.feature.settings.KeyboardPage
import dev.terncode.feature.settings.LabsNotice
import dev.terncode.feature.settings.LicencesPage
import dev.terncode.feature.settings.LinkedPage
import dev.terncode.feature.settings.MachinePage
import dev.terncode.feature.settings.MachinesPage
import dev.terncode.feature.settings.ProvidersPage
import dev.terncode.feature.settings.ScopeProject
import dev.terncode.feature.settings.ServerPage
import dev.terncode.feature.settings.ServerPageKind
import dev.terncode.feature.settings.ServerSettings
import dev.terncode.feature.settings.SettingsHome
import dev.terncode.feature.settings.SettingsHomeState
import dev.terncode.feature.settings.SettingsPage
import dev.terncode.feature.settings.SourceHosts
import dev.terncode.feature.settings.StoragePage
import dev.terncode.feature.settings.StoredPart
import dev.terncode.feature.settings.TrackedProject
import dev.terncode.feature.settings.Trackers
import dev.terncode.feature.settings.tools.ToolsPage
import dev.terncode.feature.settings.tools.hasTools
import dev.terncode.feature.voice.AloudChoices
import dev.terncode.feature.voice.AloudModels
import dev.terncode.feature.voice.AloudSection
import dev.terncode.feature.voice.MicrophoneRows
import dev.terncode.feature.voice.Microphones
import dev.terncode.feature.voice.Route
import dev.terncode.feature.voice.VoiceAdvancedPage
import dev.terncode.feature.voice.VoicePage
import dev.terncode.feature.voice.VoiceSettings
import dev.terncode.live.Backend
import dev.terncode.live.CrashLog
import dev.terncode.live.LiveMachines
import dev.terncode.live.ProblemLog
import dev.terncode.live.SoundMessages
import dev.terncode.live.callsPinnedFirst
import dev.terncode.live.order
import dev.terncode.nav.Destination
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** The settings: `Settings`, and a page of them as `Settings/<page>/…`. */
internal class SettingsFeature(private val app: AppModel) : Feature {
    private val machines = Opened<LiveMachines>(app)
    private var server: ServerSettings? = null

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val page = (at as? Destination.At)?.let { to -> SettingsPage.entries.firstOrNull { it.name == to[0] } }
        if (page == null) Home(theme, backend, onBack) else Opened(theme, at, page, backend, overlays, onBack)
    }

    @Composable
    private fun Home(theme: Theme, backend: Backend, onBack: () -> Unit) {
        val inbox by backend.inbox.state.collectAsState()
        val on = inbox.environments.filter { it.isOn }
        val online = on.count { it.link.online }
        // Which machines have the page's settings is known when they are connected.
        val calls = remember(inbox.environments) { backend.allCalls() }
        val hasTools = calls.map { m -> key(m.environmentId) { m.config.collectAsState().value } }.any(::hasTools)
        val account = if (backend.connects) (backend.account.state.collectAsState().value as? AccountState.SignedIn)?.email.orEmpty() else ""
        SettingsHome(theme, SettingsHomeState(account, if (inbox.environments.isEmpty()) "None" else "$online of ${on.size} connected"), (if (hasTools) emptySet() else NO_TOOLS) + (if (hasHomeWidgets()) emptySet() else NO_WIDGETS), ::go, onBack)
    }

    fun go(page: SettingsPage) {
        if (page == SettingsPage.Account) app.stack.push(Destination.Account) else if (page == SettingsPage.Projects) app.stack.push(Destination.At(FeatureKey.Projects)) else if (page == SettingsPage.Tasks) app.stack.push(Destination.At(FeatureKey.Tasks)) else app.stack.push(Destination.At(FeatureKey.Settings, page.name))
    }

    @Composable
    private fun Opened(theme: Theme, at: Destination.At, page: SettingsPage, backend: Backend, overlays: Overlays, onBack: () -> Unit) {
        val context = LocalContext.current
        val link = { address: String -> start(context, overlays, Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)) }
        when (page) {
            SettingsPage.Machines -> Machines(theme, at, backend, overlays, link, onBack)
            SettingsPage.Appearance -> if (at[1] == "rows") ThreadRowsPage(theme, backend.rowLayouts, overlays, onBack)
            else AppearancePage(theme, backend.prefs, Scope.entries.filter { it != Scope.Threads }.map { it.label }, onBack, onRows = { app.stack.push(Destination.At(FeatureKey.Settings, page.name, "rows")) })
            SettingsPage.Conversation -> ConversationPage(theme, backend.prefs, onBack)
            SettingsPage.Notifications -> Notifying(theme, backend.prefs, onBack)
            SettingsPage.General -> GeneralPage(theme, backend.prefs, onBack)
            SettingsPage.Keyboard -> KeyboardPage(theme, backend.prefs, onBack)
            SettingsPage.Storage -> StoragePage(theme, remember { parts(backend) + PullsFeature.stored(context) }, onBack)
            SettingsPage.Voice -> {
                val prefs by backend.prefs.prefs.collectAsState()
                val model = remember { VoiceSettings(app.scope, backend.allCalls()) { app.overlays?.toast(it) } }
                val route = Route.decode(prefs.voice)
                val choose = { r: Route -> backend.prefs.change { it.copy(voice = r.encode()) } }
                if (at[1] == "advanced") VoiceAdvancedPage(theme, model, route, prefs.voiceLanguage, overlays, choose, { l -> backend.prefs.change { it.copy(voiceLanguage = l) } }, onBack) {
                    item("microphones") { MicrophoneRows(theme, Microphones.decode(prefs.microphones), overlays) { all -> backend.prefs.change { it.copy(microphones = Microphones.encode(all)) } } }
                    item("aloud") {
                        AloudSection(theme, remember { AloudModels(app.scope) { app.overlays?.toast(it) } }, model, overlays, AloudChoices.decode(prefs.readAloud), app.reads, { app.aloud(context) }) { c -> backend.prefs.change { it.copy(readAloud = c.encode()) } }
                    }
                }
                else VoicePage(theme, model, route, overlays, prefs.dictates, { on -> backend.prefs.change { it.copy(dictates = on) } }, prefs.rawAudio == SoundMessages.ON, { on -> backend.prefs.change { it.copy(rawAudio = if (on) SoundMessages.ON else SoundMessages.OFF) } }, choose, { app.stack.push(Destination.At(FeatureKey.Settings, page.name, "advanced")) }, onBack)
            }
            SettingsPage.Threads -> Server(theme, ServerPageKind.Threads, backend, overlays, onBack) { AllowedTools(theme, model(backend)) }
            SettingsPage.SourceControl -> Server(theme, ServerPageKind.SourceControl, backend, overlays, onBack) {
                val projects by backend.projectList.collectAsState()
                SourceHosts(theme, backend.allCalls(), overlays, link)
                Trackers(theme, backend.allCalls(), projects.filter { !it.archived }.map { TrackedProject(it.environmentId, it.id, it.title) }, overlays, link)
            }
            SettingsPage.Worktrees -> Server(theme, ServerPageKind.Worktrees, backend, overlays, onBack)
            SettingsPage.Maintenance -> Server(theme, ServerPageKind.Maintenance, backend, overlays, onBack) {
                CardGroup(theme, Modifier.padding(top = 12.dp)) { ListRow(theme, SettingsPage.Access.title, icon = Icons.Shield, onClick = { go(SettingsPage.Access) }) { OpensEnd(theme) } }
            }
            SettingsPage.Access -> Server(theme, ServerPageKind.Access, backend, overlays, onBack)
            SettingsPage.Labs -> {
                val prefs by backend.prefs.prefs.collectAsState()
                Server(theme, ServerPageKind.Labs, backend, overlays, onBack, if (prefs.labsSeen) null else ({ LabsNotice(theme) { backend.prefs.change { it.copy(labsSeen = true) } } }))
            }
            SettingsPage.Tools -> {
                val model = remember { model(backend) }
                DisposableEffect(model) { onDispose(model::rest) }
                ToolsPage(theme, model, overlays, link, { go(SettingsPage.Labs) }, { machine, thread -> app.stack.push(Destination.Thread(machine, thread)) }, onBack)
            }
            SettingsPage.Providers -> ProvidersPage(theme, remember { backend.allCalls() }, connecting(backend).collectAsState(emptySet()).value, overlays, link, onBack)
            SettingsPage.Archive -> ArchivePage(theme, remember { backend.callsPinnedFirst() }, overlays, { app.stack.push(Destination.Thread(it.environmentId, it.id)) }, { m: MachineCalls, type, id -> m.order(type, id) }, onBack)
            SettingsPage.About -> if (at[1] == "licences") LicencesPage(theme, remember { context.assets.open("NOTICE").use { it.reader().readText() } }, onBack)
            else AboutPage(theme, BuildConfig.VERSION_NAME, updateLine(app), { app.stack.push(Destination.At(FeatureKey.Settings, page.name, "licences")) }, link, ::go, onBack)
            SettingsPage.Linked -> {
                val inbox by backend.inbox.state.collectAsState()
                val calls = remember(inbox.environments) { backend.allCalls() }
                LinkedPage(theme, calls, backend::addressesOf, overlays, { go(SettingsPage.Labs) }, onBack)
            }
            SettingsPage.Diagnostics -> DiagnosticsPage(theme, remember { ProblemLog.lines() }, "Tern Code ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", produceState<List<AppCrash>?>(null) { value = withContext(Dispatchers.IO) { CrashLog.recent(context) } }.value, { text -> start(context, overlays, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }, onBack)
            SettingsPage.Widgets -> HomeWidgetsPage(theme, backend, overlays, { app.stack.push(it) }, onBack)
            else -> Unit
        }
    }

    @Composable
    private fun Machines(theme: Theme, at: Destination.At, backend: Backend, overlays: Overlays, link: (String) -> Unit, onBack: () -> Unit) {
        val source = machines.of(at) { LiveMachines(backend) { app.stack.push(Destination.Pairing) } }
        if (at[1].isEmpty()) return MachinesPage(theme, source, { app.stack.push(Destination.At(FeatureKey.Settings, SettingsPage.Machines.name, it)) }, { go(SettingsPage.Linked) }, onBack, overlays)
        if (at[2] == "access") {
            val context = LocalContext.current
            return AccessPage(theme, remember(at) { backend.calls(at[1]) }, remember(at) { backend.addressesOf(at[1]) }, overlays, { text -> start(context, overlays, Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null)) }, onBack)
        }
        val row = source.machines.collectAsState().value.firstOrNull { it.id == at[1] } ?: return
        MachinePage(theme, row, remember(at) { backend.calls(at[1]) }, source, overlays, link, { app.stack.push(Destination.At(FeatureKey.Settings, SettingsPage.Machines.name, at[1], "access")) }, onBack) { app.stack.push(Destination.Pairing) }
    }

    @Composable
    private fun Server(theme: Theme, kind: ServerPageKind, backend: Backend, overlays: Overlays, onBack: () -> Unit, notice: (@Composable () -> Unit)? = null, more: @Composable () -> Unit = {}) {
        val model = remember { model(backend) }
        LaunchedEffect(model) {
            app.settingsOf?.let {
                model.choose(it.environmentId, it)
                app.settingsOf = null
            }
        }
        ServerPage(theme, kind, model, overlays, onBack, notice, more)
    }

    /** One for all pages, so the machine that was chosen on one is chosen on the next. */
    private fun model(backend: Backend) = server ?: ServerSettings(
        app.scope, backend::allCalls, { backend.inbox.state.value.projects.map { ScopeProject(it.environmentId, it.id, it.name) } }, { app.overlays?.toast(it) }, connecting(backend),
    ).also { server = it }

    /** The machines that are on their way: their settings are loading, not missing. */
    private var onTheWay: Flow<Set<String>>? = null
    private fun connecting(backend: Backend) = onTheWay ?: backend.inbox.state.map { s -> s.environments.filter { it.link.status == LinkStatus.Connecting }.mapTo(HashSet<String>()) { it.id } as Set<String> }.distinctUntilChanged().also { onTheWay = it }

    private fun parts(backend: Backend): List<StoredPart> = listOf(
        StoredPart("Pictures", "Of messages that were looked at", { backend.pictures.size() }) { backend.pictures.clear() },
        StoredPart("Files", "That were opened or handed on", { backend.files.size() }) { backend.files.clear() },
        StoredPart("Threads", "What the inbox and the last threads show at once and offline", { backend.cacheSize() }, null),
    )

    private fun start(context: Context, overlays: Overlays, intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            overlays.toast("Nothing on this phone opens that")
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private companion object {
        val NO_TOOLS = setOf(SettingsPage.Tools)
        val NO_WIDGETS = setOf(SettingsPage.Widgets)
    }
}
