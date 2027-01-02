package dev.terncode.shell

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.design.traceSection
import dev.terncode.feature.cards.CaptainPicks
import dev.terncode.feature.composer.Dictation
import dev.terncode.feature.composer.SoundAsked
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.inbox.InboxHost
import dev.terncode.feature.inbox.InboxModel
import dev.terncode.feature.inbox.InboxStart
import dev.terncode.feature.inbox.InboxTarget
import dev.terncode.feature.inbox.PastedLink
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.model.SnoozeRule
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.render.Diagrams
import dev.terncode.feature.settings.ScopeProject
import dev.terncode.feature.thread.view.ThreadJumps
import dev.terncode.feature.voice.AloudChoices
import dev.terncode.feature.voice.ReadAloud
import dev.terncode.feature.voice.VoiceChoices
import dev.terncode.live.Arrivals
import dev.terncode.live.PastedLinks
import dev.terncode.live.Phone
import dev.terncode.live.SoundMessages
import dev.terncode.live.ThreadLinks
import dev.terncode.live.VoiceDesk
import dev.terncode.nav.BackStack
import dev.terncode.nav.Destination
import dev.terncode.nav.FeatureRegistry
import dev.terncode.nav.LoadLedger
import dev.terncode.store.LaunchScreen
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What outlives the activity, so a recreated one draws from memory. [phone] is null over made-up data (bench). */
class AppModel internal constructor(source: InboxSource, internal val phone: Phone?) : InboxHost {
    val ledger = LoadLedger()
    val features = FeatureRegistry(ledger, features(this))
    val stack = BackStack<Destination>(Destination.Inbox)
    val inbox = InboxModel(source, this)
    internal val panes = PaneState(stack)

    /** Of the process. */
    val scope = MainScope()

    /** Of the window that shows the app. */
    var overlays: Overlays? by mutableStateOf(null)

    /** The inbox is in front: it may move and tick. */
    val inboxActive: State<Boolean> = derivedStateOf { panes.isFront(Destination.Inbox) }

    /** Pictures of diagrams and formulas. */
    val diagrams by lazy { Diagrams() }
    private var listening: VoiceDesk? = null

    /** Made when it is first asked for. Null while the user has it switched off: read in a composition, that follows the switch. */
    fun dictation(context: Context): Dictation? {
        if (!VoiceChoices.dictates) return null
        val backend = phone?.backend ?: return null
        return listening ?: VoiceDesk(context.applicationContext, scope, backend) { reads?.stop() }.also { listening = it }
    }

    /** What reads replies aloud; null until something was read. */
    var reads: ReadAloud? by mutableStateOf(null)
        private set

    fun aloud(context: Context): ReadAloud? {
        val backend = phone?.backend ?: return null
        return reads ?: ReadAloud(
            context.applicationContext, scope, { id -> backend.machine(id)?.let { backend.calls(id) } }, { AloudChoices.decode(backend.prefs.prefs.value.readAloud) },
            { listening?.state?.value?.isOn == true }, { overlays?.toast(it) }, backend::speaking,
        ).also { reads = it }
    }

    /** Sound for a model that hears; null where what is said becomes text. */
    fun soundMessages(context: Context, environmentId: String, draftKey: String, model: ModelKey): SoundAsked? {
        val desk = dictation(context) as? VoiceDesk ?: return null
        return SoundMessages.of(phone?.backend ?: return null, desk, environmentId, draftKey, model) { stack.push(Destination.At(FeatureKey.Settings, "Voice")) }
    }

    /** Which request of each captain is in front: the chat and the page of its threads share it. */
    internal val captainPicks = CaptainPicks()

    init {
        phone?.backend?.let { b -> b.makeCaptain = { key -> withContext(Dispatchers.Main) { CaptainDesk(this@AppModel, b).makeNow(key) } } }
    }

    /** The project the next page of settings is about; taken by it. */
    var settingsOf: ScopeProject? = null

    /** From the list: beside it nothing else is kept. */
    internal fun show(to: Destination) {
        if (panes.panes.wide) stack.show(to) else stack.push(to)
    }

    override fun open(target: InboxTarget) {
        when (target) {
            is InboxTarget.Thread -> {
                target.messageId?.let { ThreadJumps.request(target.key.environmentId, target.key.threadId, it) }
                show(Destination.Thread(target.key.environmentId, target.key.threadId))
            }
            is InboxTarget.NewThread -> stack.push(Destination.NewThread(target.project?.environmentId, target.project?.id))
            InboxTarget.Usage -> stack.push(Destination.Usage)
            InboxTarget.Settings, InboxTarget.HiddenModels -> stack.push(Destination.Settings)
            InboxTarget.Appearance -> stack.push(Destination.At(FeatureKey.Settings, "Appearance"))
            InboxTarget.Archive -> stack.push(Destination.At(FeatureKey.Settings, "Archive"))
            InboxTarget.Projects -> stack.push(Destination.At(FeatureKey.Projects))
            InboxTarget.Triage -> triage()
            InboxTarget.AddProject -> stack.push(ProjectsFeature.add(""))
            InboxTarget.ScheduledTasks -> stack.push(Destination.At(FeatureKey.Tasks))
            InboxTarget.AddEnvironment -> if (phone == null) later("Pairing") else stack.push(Destination.Pairing)
            is InboxTarget.Pasted -> openPasted(target.text)
            is InboxTarget.Badge -> openBadge(target.key, target.kind)
        }
    }

    private fun openPasted(text: String) {
        val backend = phone?.backend ?: return
        val to = Arrivals.pasted(PastedLinks.of(text) ?: return, backend)
        if (stack.top.value != to) show(to)
    }

    override fun pasted(text: String): PastedLink? = PastedLinks.offer(text)

    /** A thread that looks into what is wrong with T3 on a machine. */
    private fun triage() {
        val backend = phone?.backend ?: return
        val online = backend.allCalls().filter { it.online.value }
        if (online.isEmpty()) return overlays?.toast("No machine is there").let { }
        if (online.size == 1) return triageOn(online[0])
        overlays?.choose("Triage on", online.map { Choice(it, it.name, icon = Icons.Laptop) }) { triageOn(it) }
    }

    private fun triageOn(m: MachineCalls) {
        val backend = phone?.backend ?: return
        scope.launch {
            val id = backend.scratch(m.environmentId) ?: return@launch
            val answer = m.ask("server.prepareTriage", buildJsonObject {
                put("client", buildJsonObject {
                    put("label", "Tern Code")
                    put("deviceType", "mobile")
                    put("os", "Android")
                })
            }, 120_000)
            val prompt = answer.value?.text("prompt")
            if (prompt == null) overlays?.toast((answer.trouble(m.name) ?: "It could not be prepared") + ". Run npx t3 triage on that machine instead.") else {
                backend.giveNew(prompt)
                stack.push(Destination.NewThread(m.environmentId, id))
            }
        }
    }

    private fun later(what: String) {
        overlays?.toast("$what: not built yet")
    }

    override fun snoozes(environmentId: String): List<SnoozeRule> = phone?.backend?.calls(environmentId)?.config?.value.at("settings").list("snoozePresets").mapNotNull { r ->
        when (r.text("kind")) {
            "after" -> SnoozeRule(r.int("minutes"), "", "")
            "at" -> SnoozeRule(0, r.words("day"), r.words("time"))
            else -> null
        }
    }.takeIf { it != USUAL }.orEmpty()

    override fun linkOf(key: ThreadKey): String = ThreadLinks.hosted(key)

    override fun threadMenu(key: ThreadKey, at: androidx.compose.ui.geometry.Rect, context: Context) = RowMenu(this, key, context).items()

    override val recentSearches: List<String> get() = phone?.backend?.prefs?.searches.orEmpty()

    override fun keepSearches(history: List<String>) {
        phone?.backend?.prefs?.searched(history)
    }

    override val listFilter: dev.terncode.feature.inbox.model.ListFilter
        get() = phone?.backend?.prefs?.listFilter ?: dev.terncode.feature.inbox.model.ListFilter()

    override fun keepFilter(filter: dev.terncode.feature.inbox.model.ListFilter) {
        phone?.backend?.prefs?.filtered(filter)
    }

    override val openFolds: Pair<Boolean, Boolean> get() = phone?.backend?.prefs?.openFolds ?: (false to false)

    override fun keepFolds(snoozed: Boolean, settled: Boolean) {
        phone?.backend?.prefs?.folded(snoozed, settled)
    }

    override val toggledGroups: Set<String> get() = phone?.backend?.prefs?.toggledGroups.orEmpty()

    override fun keepGroups(toggled: Set<String>) {
        phone?.backend?.prefs?.groupsToggled(toggled)
    }

    override fun mayChange(environmentId: String): Boolean = phone?.backend?.calls(environmentId)?.grants?.value?.grants("orchestration:operate") != false

    @Composable
    override fun Notice(theme: Theme) {
        StrainNotice(theme, this)
        UpdateNotice(theme, this)
    }

    @Composable
    override fun ScopeList(theme: Theme, scope: Scope) {
        val key = when (scope) {
            Scope.Threads, Scope.PullRequests -> FeatureKey.PullRequests
            Scope.Issues -> FeatureKey.Issues
            Scope.Workflows -> FeatureKey.Workflows
        }
        features[key].ScopeList(theme)
    }

    /** For the next start. */
    internal fun screen(): LaunchScreen = when (val top = stack.top.value) {
        is Destination.Thread -> LaunchScreen("thread", top.environmentId, top.threadId)
        else -> LaunchScreen("inbox")
    }

    /** A new thread's launch went on under another id (T3 #49292): the screen that showed the first shows the second. */
    internal fun relaunched(from: ThreadKey, to: ThreadKey) {
        val old = Destination.Thread(from.environmentId, from.threadId)
        if (stack.staying.none { it.value == old }) return
        val wasTop = stack.top.value == old
        stack.remove(old)
        if (wasTop) stack.push(Destination.Thread(to.environmentId, to.threadId))
    }

    companion object {
        @Volatile
        private var made: AppModel? = null
        private val ready = CountDownLatch(1)

        @Volatile
        private var isWanted = false

        /** A window of the app is being made: from now on it needs its machines. Main thread, as early as it is known. */
        fun wanted() {
            isWanted = true
            // [warm] sets the one and then reads the other: whichever comes second connects.
            made?.phone?.connect()
        }

        /** Started on a background thread by the application; the activity waits for it if it has to, but not for ever. */
        fun warm(app: Application) {
            val model = traceSection("tern warm model") {
                val phone = Phone(app)
                phone.load()
                val model = AppModel(phone.backend.inbox, phone)
                phone.backend.relaunched = { from, to -> model.scope.launch { model.relaunched(from, to) } }
                phone.backend.nobody = { model.scope.launch { if (model.stack.size == 1) model.stack.show(AccountFeature.WELCOME) } }
                phone.follow(app, model::screen)
                synchronized(this) { if (made == null) made = model }
                ready.countDown()
                // For a broadcast of the home screen's widgets alone no machine is asked: they are drawn from what is kept.
                if (isWanted || phone.staysConnected) phone.connect(background = !isWanted)
                model
            }
            InboxStart.warm(app, model.inbox.source)
        }

        /** The bench build can ask for made-up data with the [intent] that starts it. Null: the cache is not read yet. */
        fun of(intent: Intent?, patienceMillis: Long): AppModel? {
            val asked = intent?.let { InboxStart.asked(it) }
            if (asked != null) return synchronized(this) { AppModel(asked, null).also { made = it } }
            ready.await(patienceMillis, TimeUnit.MILLISECONDS)
            return made
        }
    }
}

/** What a machine has that the user never changed: the menu has its own then. */
private val USUAL = listOf(SnoozeRule(60, "", ""), SnoozeRule(180, "", ""), SnoozeRule(0, "today", "18:00"), SnoozeRule(0, "tomorrow", "09:00"), SnoozeRule(0, "monday", "09:00"))
