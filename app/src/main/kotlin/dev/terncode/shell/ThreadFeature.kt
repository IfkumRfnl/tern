package dev.terncode.shell

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.coroutineScope
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Choice
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.browser.Tunnel
import dev.terncode.feature.cards.CaptainAsk
import dev.terncode.feature.cards.CaptainCards
import dev.terncode.feature.cards.CardAnswer
import dev.terncode.feature.cards.CardHost
import dev.terncode.feature.cards.CardSlot
import dev.terncode.feature.cards.MoveState
import dev.terncode.feature.cards.ThreadCard
import dev.terncode.feature.composer.ComposerHost
import dev.terncode.feature.composer.ComposerStart
import dev.terncode.feature.composer.Dictation
import dev.terncode.feature.composer.PickKind
import dev.terncode.feature.composer.ThreadDock
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.Skill
import dev.terncode.feature.composer.rememberComposer
import dev.terncode.feature.composer.request.rememberRequests
import dev.terncode.feature.files.Place
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.pulls.PullKey
import dev.terncode.feature.render.Drawing
import dev.terncode.feature.render.McpAppView
import dev.terncode.feature.render.McpModel
import dev.terncode.feature.render.RenderedPage
import dev.terncode.feature.render.previewTheme
import dev.terncode.feature.settings.LinkFlow
import dev.terncode.feature.settings.LinkTarget
import dev.terncode.feature.settings.SettingsPage
import dev.terncode.feature.settings.linksOn
import dev.terncode.feature.settings.originOf
import dev.terncode.feature.settings.tools.McpOutcome
import dev.terncode.feature.settings.tools.McpTarget
import dev.terncode.feature.settings.tools.mcpSignIn
import dev.terncode.feature.thread.ThreadHost
import dev.terncode.feature.thread.ThreadScreen
import dev.terncode.feature.thread.model.CaptainBar
import dev.terncode.feature.thread.model.HandoffEnd
import dev.terncode.feature.thread.model.PageRef
import dev.terncode.feature.thread.model.homeWidgetId
import dev.terncode.feature.thread.ui.HandoffName
import dev.terncode.feature.thread.ui.PictureAct
import dev.terncode.feature.thread.ui.TakeOff
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PullPhase
import dev.terncode.feature.thread.view.ReadsAloud
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadJumps
import dev.terncode.feature.thread.view.WorkspaceTool
import dev.terncode.feature.voice.AloudBar
import dev.terncode.feature.voice.AloudChoices
import dev.terncode.live.AloudDesk
import dev.terncode.live.CaptainMove
import dev.terncode.live.Drafts
import dev.terncode.live.LinkPaths
import dev.terncode.live.PullLink
import dev.terncode.live.QuestionFiles
import dev.terncode.live.QueuedEdit
import dev.terncode.live.ThreadLinks
import dev.terncode.live.WebLinks
import dev.terncode.live.order
import dev.terncode.live.pullKeyOf
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind
import dev.terncode.nav.Destination
import java.io.File
import java.time.Instant
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The thread destination: the timeline of `:feature:thread` with the composer of `:feature:composer` in its dock. The two
 * do not know each other; what one needs of the other is put together here.
 */
internal class ThreadFeature(private val app: AppModel) : Feature {
    /** Of the threads on the stack: an activity that is made anew draws from memory. */
    private val open = HashMap<Destination.Thread, OpenThread>()

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.Thread ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val thread = remember(to) { open.getOrPut(to) { OpenThread.of(app, context.applicationContext, to) } }
        val active: State<Boolean> = remember(to) { derivedStateOf { app.panes.isFront(to) } }
        val pickers = rememberPickers(app, Drafts.key(to.environmentId, to.threadId))
        val answerPickers = rememberTargetedPickers(app)
        val host = remember(thread, context, onBack, pickers, answerPickers) { ScreenHost(app, thread, to, context, pickers, answerPickers, onBack) }
        DisposableEffect(to, host) {
            hosts[to] = host
            onDispose { if (hosts[to] === host) hosts.remove(to) }
        }
        val inPlace = remember(to) { app.stack.entries.lastOrNull { it.value == to }?.inPlace == true }
        val composer = rememberComposer(thread.composer, overlays, host).also { host.composer = it }
        val requests = rememberRequests(composer)
        // While a run goes on, Send with nothing typed is Stop: the thread has no strip of its own for it.
        val stop = dev.terncode.feature.thread.ui.runStop(thread.model, overlays)
        val resume = thread.model.source.frame.collectAsState().value.dock.resume
        SideEffect {
            composer.stopper = stop?.let { dev.terncode.feature.composer.Stopper(it.busy, it.stop) }
            composer.resumer = resume?.let { dev.terncode.feature.composer.Resumer(it.busy) { thread.model.source.dispatch(ThreadAction.Resume) } }
        }
        LaunchedEffect(composer) {
            snapshotFlow { active.value }.collect {
                composer.active = it
                // A reading ends with its thread: when another one is shown, or this one is closed. A page over it is neither.
                if (it) app.reads?.shown(aloudPlace(to))
            }
        }
        // Not seen while the app is away, though its connection may stay: what ends meanwhile is news, and is seen on coming back.
        LifecycleStartEffect(thread) {
            val following = lifecycle.coroutineScope.launch { snapshotFlow { active.value }.collect(thread::active) }
            onStopOrDispose {
                following.cancel()
                thread.active(false)
            }
        }
        LaunchedEffect(thread) { thread.composer.follow() }
        // A queued message that starts while it is edited ends the edit (T3's composer does the same).
        LaunchedEffect(thread, composer) {
            snapshotFlow { composer.edited?.let { !thread.model.isQueued(it) } == true }.collect { if (it) composer.editedLeft() }
        }
        SpeakThread(app, thread.live, ThreadKey(to.environmentId, to.threadId), active)
        // A message search pick: the thread opens at that message (T3's threadMessageJump).
        LaunchedEffect(thread) {
            snapshotFlow { active.value && ThreadJumps.waits(to.environmentId, to.threadId) }.collect { if (it) ThreadJumps.take(to.environmentId, to.threadId)?.let(thread.model::jumpTo) }
        }
        // Agents that look at a page of theirs see it as it will be seen here.
        LaunchedEffect(to, theme) {
            val calls = app.phone?.backend?.calls(to.environmentId) ?: return@LaunchedEffect
            snapshotFlow { active.value }.combine(calls.config) { on, c -> on && c.at("environment", "capabilities").flag("htmlPreviewTheme") }.distinctUntilChanged().collectLatest { on ->
                if (on) calls.follow("subscribeHtmlPreviewTheme", buildJsonObject {
                    put("threadId", to.threadId)
                    put("theme", previewTheme(theme))
                }).collect { }
            }
        }
        LaunchedEffect(thread) { thread.live?.frame?.map { it.title }?.distinctUntilChanged()?.collect { app.phone?.shortcuts?.opened(ThreadKey(to.environmentId, to.threadId), it) } }
        SideEffect {
            thread.live?.cards?.movedLocally = { there ->
                app.scope.launch {
                    app.stack.push(Destination.Thread(there.environmentId, there.threadId))
                    app.stack.remove(to)
                }
            }
        }
        SideEffect { thread.live?.forked = { to -> app.scope.launch { app.stack.push(Destination.Thread(to.environmentId, to.threadId)) } } }
        DisposableEffect(to) {
            onDispose {
                if (app.stack.staying.none { it.value == to }) {
                    open.remove(to)?.close()
                    app.reads?.left(aloudPlace(to))
                } else thread.active(false)
            }
        }
        ThreadScreen(theme, thread.model, overlays, host, active, over = { ThreadBrowserFloat(app, theme, to) }, inPlace = inPlace) { modifier, queue, crown ->
            val cards = thread.live?.cards
            val card = cards?.cards?.collectAsState()?.value?.firstOrNull()
            if (card is ThreadCard.Moving) LaunchedEffect(card, active.value) { if (active.value) host.followed(card) }
            // The copy that a moved thread leaves takes no messages.
            if (card is ThreadCard.Moving && card.closes) Column(modifier.fillMaxWidth().surface(theme.bg.base).windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 12.dp)) { CardSlot(theme, card, cards, host) }
            else ThreadDock(theme, composer, requests, modifier, crown = crown, queue = {
                queue()
                app.reads?.let { r -> AloudBar(theme, r, aloudPlace(to), overlays, thread.model::spokenAway, thread.model::toSpoken, thread.model::jumpTo) { speed -> app.phone?.backend?.prefs?.change { it.copy(readAloud = AloudChoices.decode(it.readAloud).copy(speed = speed).encode()) } } }
            }, strip = {
                MissingWorkspaceSlot(theme, app, to)
                if (card != null) CardSlot(theme, card, cards, host)
                cards?.captain?.let { c -> CaptainCards(theme, aloudPlace(to), c.asks.collectAsState().value, app.captainPicks, c, host::ofAsk) }
            })
        }
    }

    /** Of the thread that is open. */
    private val hosts = HashMap<Destination.Thread, ScreenHost>()

    fun key(at: Destination.Thread, command: KeyCommand) {
        val host = hosts[at] ?: return
        when (command) {
            KeyCommand.Files -> host.open(WorkspaceTool.Files)
            KeyCommand.Terminal -> host.open(WorkspaceTool.Terminal)
            KeyCommand.Review -> host.open(WorkspaceTool.Changes)
            KeyCommand.CopyLink -> host.copyLink()
            KeyCommand.Stop -> open[at]?.model?.source?.dispatch(ThreadAction.Stop)
            else -> Unit
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit
}

private fun aloudPlace(to: Destination.Thread) = "${to.environmentId}/${to.threadId}"

private class ScreenHost(
    private val app: AppModel,
    private val thread: OpenThread,
    private val to: Destination.Thread,
    private val context: Context,
    private val pickers: ((PickKind) -> Unit)?,
    private val answerPickers: ((String, PickKind) -> Unit)?,
    private val onBack: () -> Unit,
) :
    ThreadHost, ComposerHost, CardHost {
    @Composable
    override fun saysLimit(): Boolean = thread.live?.cards?.cards?.collectAsState()?.value?.firstOrNull() is ThreadCard.Limit

    override fun openThread(threadId: String) {
        app.stack.push(Destination.Thread(to.environmentId, threadId))
    }

    override fun back() = onBack()

    override fun copy(text: String) {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Text", text))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) app.overlays?.toast("Copied")
    }

    override fun share(text: String) = start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

    /** The machine's own localhost is shown here: the phone has none of its pages. */
    override fun openLink(address: String) = Tunnel.localOf(address)?.let { app.stack.push(BrowserFeature.local(to.environmentId, to.threadId, it)) }?.let { } ?: native(address)?.let { app.stack.push(it) }?.let { } ?: openWebLink(app, address) { start(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addCategory(Intent.CATEGORY_BROWSABLE)) }

    /** A pull request or an issue is opened here. */
    private fun native(address: String): Destination? = app.phone?.backend?.let { WebLinks.destination(it, to.environmentId, thread.live?.projectId.orEmpty(), address) }

    private fun start(intent: Intent) {
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            app.overlays?.toast("Nothing on this phone opens that")
        }
    }

    private val key = ThreadKey(to.environmentId, to.threadId)

    override fun triage(at: androidx.compose.ui.geometry.Rect, leave: () -> Unit) = app.titleActions(key, at, context, leave)

    override fun shareThread() = share(ThreadLinks.hosted(key))

    override fun copyLink() {
        copy(ThreadLinks.hosted(key))
        app.overlays?.toast("Link copied")
    }

    override fun rename() {
        val live = thread.live ?: return later("Renaming")
        app.overlays?.ask("Rename thread", "Title", "Rename", start = live.frame.value.title, about = "Leave it empty for a title that T3 makes up.", mayBeEmpty = true, done = live::rename)
    }

    private val chips = MessageChips(app.overlays, ::copy, { path -> place()?.let { openFileAt(it, path) } }, ::openAttachment) { key ->
        app.stack.push(Destination.Thread(key.environmentId.ifEmpty { to.environmentId }, key.threadId))
    }

    /** A thread opens here; a context, quote, skill or model does what T3's chip does. */
    override fun openMention(target: Target) {
        val to = ThreadLinks.parse(target.href, to.environmentId)
        if (to != null) {
            app.stack.push(Destination.Thread(to.environmentId, to.threadId))
            return
        }
        workflowRun(target.href)?.let {
            app.stack.push(it)
            return
        }
        val place = place()
        val live = thread.live
        when (target.kind) {
            TargetKind.CONTEXT -> if (dev.terncode.feature.thread.model.SecretRefs.isSecret(target.href)) chips.secret() else chips.context(Chips.contextId(target.href)?.let { Chips.record(live?.messages.orEmpty(), it) }, target.title.orEmpty())
            TargetKind.CITATION -> Chips.citation(target.href)?.let { chips.citation(it, this.to.environmentId) } ?: later("Opening quotes")
            TargetKind.SKILL -> target.href.drop(1).let { name -> chips.skill(name, skillsHere().firstOrNull { it.name == name }) }
            TargetKind.MODEL -> chips.model(target.href)
            else -> if (place != null) openFileAt(place, target.href) else later("Opening ${target.kind.name.lowercase()}s")
        }
    }

    private val links = LinkMenus(app, context, to.environmentId, ::place, ::follow, ::copy, ::places, ::diffOf)

    /** What a tap on it does. */
    private fun follow(target: Target) = if (WEB.containsMatchIn(target.href) && ThreadLinks.parse(target.href, to.environmentId) == null) openLink(target.href) else openMention(target)

    override fun linkMenu(target: Target) = links.of(target)
    var composer: dev.terncode.feature.composer.ComposerControl? = null
    override val cites: Boolean get() = composer != null
    override val clockAhead get() = dev.terncode.sync.ServerClock.offset(to.environmentId)

    override fun editQueued(message: dev.terncode.feature.thread.view.Queued, save: (String, List<String>?) -> Unit) =
        composer?.editQueued(message.whole, message.files.map { dev.terncode.feature.composer.QueuedFile(it.id, it.name) }, message.id, save) != null

    override fun cite(quote: dev.terncode.feature.thread.model.Quote) = composer?.insert(dev.terncode.feature.thread.model.Citations.link(to.environmentId, to.threadId, quote)) == true

    /** A quote chip of the draft: T3's sheet, with its comment and Remove from draft. */
    override fun openQuote(href: String, comment: (String) -> Boolean, remove: () -> Unit) {
        val c = Chips.citation(href) ?: return
        app.overlays?.quote(c, QuoteActions(goTo = { chips.goTo(c, to.environmentId) }, copy = ::copy, comment = comment, remove = remove))
    }

    /** The skills of the thread's agent where it works. */
    private fun skillsHere(): List<Skill> {
        val backend = app.phone?.backend ?: return emptyList()
        val instance = thread.live?.providerInstanceId.orEmpty()
        return backend.workspaces.of(to.environmentId, instance, thread.live?.folder)?.skills ?: backend.catalog(to.environmentId).skills(instance)
    }

    override fun openAttachment(file: AttachmentMark) {
        val backend = app.phone?.backend ?: return later("Attachments")
        app.overlays?.toast("Fetching the file…")
        app.scope.launch {
            val here = backend.staying(to.environmentId) { backend.files.attachment(to.environmentId, file.id, file.name) { app.overlays?.toast(it) } }
            if (here != null) app.stack.push(FilesFeature.local(here))
        }
    }

    override fun picture(file: AttachmentMark, act: PictureAct) = pictureAct(app, context, to.environmentId, file, act)

    /** Where the thread works: its worktree, or its project's folder. */
    private fun place(): Place? = thread.live?.folder?.takeIf { it.isNotEmpty() }?.let { Place(to.environmentId, it, to.threadId) }

    private fun home(): String? = app.phone?.backend?.calls(to.environmentId)?.config?.value.text("homeDirectory")

    override val pastes = dev.terncode.feature.cards.SecretPastes()
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /** After the change it came with: a field is not changed from inside its own change. */
    override fun fillSecret(value: String, taken: () -> Unit): Boolean = pastes.give(value).also { if (it) main.post(taken) }

    override fun modelName(instance: String, model: String): String? =
        app.phone?.backend?.catalog(to.environmentId)?.catalog?.get(dev.terncode.feature.composer.model.ModelKey(instance, model))?.name

    override fun handoffName(end: HandoffEnd): HandoffName {
        val backend = app.phone?.backend ?: return super<ThreadHost>.handoffName(end)
        val catalog = backend.catalog(to.environmentId)
        val driver = catalog.driver(end.instance) ?: return super<ThreadHost>.handoffName(end)
        val account = catalog.catalog.instance(end.instance)?.name ?: end.instance
        val model = catalog.catalog[dev.terncode.feature.composer.model.ModelKey(end.instance, end.model)]
        return HandoffName(driver, (model?.shortName ?: model?.name ?: end.model).ifEmpty { account }, account, backend.choices.accounts(to.environmentId, catalog)[end.instance])
    }

    override fun sayAccount(name: HandoffName) {
        app.overlays?.toast("${name.label}: ${name.account}")
    }

    override fun account(agent: dev.terncode.feature.thread.model.AgentCard): dev.terncode.design.icons.AccountBadge? {
        val backend = app.phone?.backend ?: return null
        val machine = agent.runsIn.ifEmpty { to.environmentId }
        return backend.choices.accounts(machine, backend.catalog(machine))[agent.instance]
    }

    private fun places() = thread.live?.places(home()) ?: dev.terncode.live.LinkPlaces.NONE

    /** T3's "Open diff" of a file link: the review of the latest turn that changed it, at the file. */
    private fun diffOf(path: String): (() -> Unit)? = thread.live?.changeOf(path)?.let { (turn, file) ->
        { (app.features[FeatureKey.Changes] as? ChangesFeature)?.openAt(to.environmentId, to.threadId, turn, file) }
    }

    /** `src/x.kt`, `./x.kt:12`, `~/x.kt`, `../x.kt`, `file:///c:/x.kt#L12`. */
    private fun openFileAt(place: Place, href: String) {
        val (written, line) = FileChip.split(href)
        val path = LinkPaths.resolve(written, place.folder, home()) ?: written
        // A folder opens in the tree, down to it.
        val folder = path.takeIf { it.endsWith('/') || it.endsWith('\\') }?.let { place.inside(it.trimEnd('/', '\\')) }
        if (folder != null) {
            app.stack.push(FilesFeature.tree(place, folder))
            return
        }
        openFound(app, place, place.inside(path)?.ifEmpty { null } ?: path, line, written, ::places)
    }
    override fun openPull(url: String) {
        thread.live?.pulls?.firstOrNull { it.url == url }?.let { app.stack.push(Destination.At(FeatureKey.PullRequests, *it.key.args())) } ?: pulls()
    }

    override fun open(tool: WorkspaceTool) {
        if (app.phone == null) return later(tool.name)
        when (tool) {
            WorkspaceTool.Changes -> app.stack.push(Destination.Changes(to.environmentId, to.threadId))
            WorkspaceTool.PullRequest -> pulls()
            WorkspaceTool.Files -> place()?.let { app.stack.push(FilesFeature.tree(it)) } ?: app.overlays?.toast("This thread's folder is not known yet")
            WorkspaceTool.Git -> git()
            WorkspaceTool.Terminal -> terminal()
            WorkspaceTool.Browser -> app.stack.push(BrowserFeature.home(to.environmentId, to.threadId))
            WorkspaceTool.SideChats -> sideChats()
            WorkspaceTool.Devices -> app.stack.push(Destination.At(FeatureKey.Devices, to.environmentId, to.threadId))
            WorkspaceTool.Agents, WorkspaceTool.Background -> app.stack.push(Destination.At(FeatureKey.Agents, to.environmentId, to.threadId))
        }
    }

    override val sideChat: (() -> Unit)? get() = thread.live?.takeIf { !it.isSideChat }?.let { it::startSideChat }

    override val mergeBack: (() -> Unit)? get() = thread.live?.takeIf { it.mergeBackTarget != null }?.let { it::mergeBack }

    override val deleteSideChat: (() -> Unit)?
        get() = thread.live?.takeIf { it.isSideChat }?.let {
            { app.overlays?.confirm("Delete this side chat?", "What was said here is gone. The thread beside it stays as it is.", "Delete") { delete(to.threadId, andBack = true) } }
        }

    private fun delete(threadId: String, andBack: Boolean) {
        val backend = app.phone?.backend ?: return
        app.scope.launch {
            val trouble = backend.calls(to.environmentId).order("thread.delete", threadId)
            if (trouble != null) app.overlays?.toast(trouble) else if (andBack) onBack()
        }
    }

    private fun sideChats() {
        val all = thread.live?.cards?.sideChats.orEmpty()
        app.overlays?.choose("Side chats", all.map { Choice(it.id, it.title, when (it.pendingRuntimeRequest?.kind) { null -> null; "user_input" -> "Asks something"; else -> "Asks for approval" }, Icons.Question) }) { openThread(it) }
    }

    override val guests: (() -> Unit)?
        get() {
            val live = thread.live ?: return null
            val isOn = app.phone?.backend?.catalog(to.environmentId)?.setting("guestSharingEnabled").let { (it as? JsonPrimitive)?.booleanOrNull } == true
            return if (isOn || live.guestShare is JsonObject) ({ guestLink() }) else null
        }

    private fun guestLink() {
        val live = thread.live ?: return
        val calls = app.phone?.backend?.calls(to.environmentId) ?: return
        val share = live.guestShare as? JsonObject
        val isOver = share.text("expiresAt")?.let { runCatching { Instant.parse(it) }.getOrNull() }?.isBefore(Instant.now()) == true
        val waits = share.list("messages").any { it.text("status") == "pending" }
        val now = if (share == null || isOver) "It works once, for one person, and for 24 hours. They see the whole thread, with what commands printed and the agent's reasoning. What they write waits for you."
        else share.text("guestName")?.let { "$it is a guest now. A new link ends that." } ?: "A link waits to be used. A new one ends it."
        fun make() {
            app.scope.launch {
                app.overlays?.toast("Making a link…")
                val answer = calls.ask("guestShare.create", buildJsonObject { put("threadId", to.threadId) })
                val url = answer.value.text("url")
                if (url == null) app.overlays?.toast(answer.trouble(calls.name) ?: "No link came")
                // Said once: the machine does not keep it.
                else app.overlays?.choose("Guest link", listOf(Choice(true, "Share it", "To one person", Icons.Share), Choice(false, "Copy it", url, Icons.Copy))) { if (it) share(url) else copy(url) }
            }
        }
        val choices = buildList {
            add(Choice(0, if (share != null && !isOver) "Make a new link" else "Make a link", if (waits) "Answer what the guest wrote first" else now, Icons.Link))
            if (share != null) add(Choice(1, "Stop sharing", "The guest is out, and the link is dead", Icons.Close))
        }
        app.overlays?.choose("Guest link", choices) {
            if (it == 1) app.scope.launch { calls.order("thread.guest-share.close", to.threadId)?.let { t -> app.overlays?.toast(t) } }
            else if (waits) app.overlays?.toast("Answer what the guest wrote first")
            else make()
        }
    }

    override fun openUsage(): Boolean {
        app.stack.push(Destination.Usage)
        return true
    }

    override fun deleteSideChat(id: String, title: String) = ThreadBesides.deleteSideChat(app, to.environmentId, id)

    override fun stopGuestShare() = ThreadBesides.stopGuestShare(app, to.environmentId, to.threadId)

    override fun promptLink(prompt: String): String? = dev.terncode.live.PromptLinks.build(prompt)

    override fun useTemplate(prompt: String) = ThreadBesides.useTemplate(composer, prompt)

    override fun openConnections() { app.stack.push(Destination.Settings) }

    override fun addMachine() { app.stack.push(Destination.Pairing) }

    override val openInDevin: (() -> Unit)? get() = EditorOpen.opener(app.phone?.backend?.calls(to.environmentId), thread.live?.let { it.worktree.ifEmpty { it.root } }.orEmpty(), EditorOpen.DEVIN, app.scope) { app.overlays }

    override val move: (() -> Unit)? get() = thread.live?.takeIf { !it.isSideChat && it.canStartMove && canMove() }?.let { { move(null) } }

    override val makeProject: (() -> Unit)?
        get() {
            val live = thread.live?.takeIf { it.worktree.isNotEmpty() } ?: return null
            val calls = app.phone?.backend?.calls(to.environmentId) ?: return null
            val config = calls.config.value
            if (!config.at("environment", "capabilities").flag("threadProjectFromScratch") || config.text("scratchWorkspaceRoot").let { it == null || it.trimEnd('/', '\\') != live.root.trimEnd('/', '\\') }) return null
            return {
                app.scope.launch {
                    val answer = calls.ask("projects.createFromThread", buildJsonObject { put("threadId", to.threadId) }, 60_000)
                    app.overlays?.toast(answer.trouble(calls.name) ?: "It is a project now")
                }
            }
        }

    private fun canMove() = app.phone?.backend?.calls(to.environmentId)?.let { linksOn(it) && it.config.value.at("environment", "capabilities").flag("threadImport") } == true

    override fun openThreads() {
        app.stack.push(Destination.At(FeatureKey.Agents, to.environmentId, to.threadId))
    }

    override fun openSetup() {
        val cards = thread.live?.cards ?: return
        val overlays = app.overlays ?: return
        overlays.openSheet("Worktree setup") { sheet -> dev.terncode.feature.cards.SetupSheet(overlays.theme, cards, clockAhead, sheet::close) }
    }

    override fun move(card: ThreadCard.Move?) {
        MoveThread(app, to).choose(card)
    }

    override fun follow(card: ThreadCard.Moving) {
        val there = app.phone?.backend?.inbox?.environment(card.environmentId)
        if (there != null) app.stack.push(Destination.Thread(card.environmentId, card.to))
        else app.stack.push(Destination.At(FeatureKey.Linked, to.environmentId, card.environmentId, card.to, card.label.ifEmpty { "another machine" }, thread.live?.frame?.value?.title.orEmpty()))
    }

    /** A thread that moves while it is looked at is gone along with, once. */
    fun followed(card: ThreadCard.Moving) {
        if (card.state != MoveState.Departed || !thread.follows) return
        thread.follows = false
        val backend = app.phone?.backend ?: return
        backend.calls(card.environmentId).takeIf { it.online.value } ?: return
        // What was written here and not sent goes along.
        carryDraft(backend, key, ThreadKey(card.environmentId, card.to))
        app.stack.remove(to)
        app.stack.push(Destination.Thread(card.environmentId, card.to))
    }

    override fun openCaptain(captain: CaptainBar) {
        val there = app.phone?.backend?.inbox?.environment(captain.environmentId)
        app.stack.push(if (there != null) Destination.Thread(captain.environmentId, captain.threadId) else Destination.At(FeatureKey.Linked, to.environmentId, captain.environmentId, captain.threadId, "another machine", captain.title))
    }

    override fun leaveCaptain(captain: CaptainBar) {
        CaptainDesk(app, app.phone?.backend ?: return).move(listOf(key), CaptainMove(ThreadKey(captain.environmentId, captain.threadId), takes = false))
    }

    private val askHosts = HashMap<String, CardHost>()

    /** For what a thread of this captain asks, which may be on another machine. */
    fun ofAsk(ask: CaptainAsk): CardHost = askHosts.getOrPut(ask.environmentId) {
        object : CardHost by this {
            override fun openThread(threadId: String) {
                app.stack.push(Destination.Thread(ask.environmentId, threadId))
            }

            override fun link(card: ThreadCard.Link, give: suspend (CardAnswer) -> String?) = linkOn(ask.environmentId, card, give)
        }
    }

    override fun link(card: ThreadCard.Link, give: suspend (CardAnswer) -> String?) = linkOn(to.environmentId, card, give)

    private fun linkOn(environmentId: String, card: ThreadCard.Link, give: suspend (CardAnswer) -> String?) {
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val here = backend.calls(environmentId)
        val flow = LinkFlow(backend::allCalls, backend::addressesOf, overlays)
        fun with(target: LinkTarget) = flow.access(target, card.access.ifEmpty { null }) { access, code -> give(CardAnswer.Link(target.environmentId, target.label, target.urls, access.wire, code)) }
        app.scope.launch {
            val linked = here.ask("peerLinks.list").value.list("links").filter { it.text("status") != "expired" }.mapNotNullTo(HashSet()) { it.text("environmentId") }
            // An address that the agent wrote is only an address, whatever machine it says that is: unless it is one of a machine this phone knows.
            val origin = originOf(card.url)
            val asked = if (card.url.isEmpty()) card.environmentId.ifEmpty { null } else backend.allCalls().map { it.environmentId }.singleOrNull { origin != null && origin in backend.addressesOf(it) }
            val urls = asked?.let(backend::addressesOf).orEmpty().ifEmpty { if (card.url.isEmpty()) emptyList() else listOfNotNull(origin) }
            if (asked != null && asked in linked) give(CardAnswer.Linked(asked))?.let { overlays.toast(it) }
            else if (urls.isNotEmpty()) with(LinkTarget(asked.orEmpty(), backend.allCalls().firstOrNull { it.environmentId == asked }?.name ?: urls.first(), urls))
            else flow.choose(here, linked, card.hint, { id -> app.scope.launch { give(CardAnswer.Linked(id))?.let { overlays.toast(it) } } }, ::with)
        }
    }

    override val savePlan: ((String) -> Unit)?
        get() {
            val place = place() ?: return null
            val calls = app.phone?.backend?.calls(to.environmentId) ?: return null
            return { text ->
                app.overlays?.ask("Save the plan", "Path in the workspace", "Save", start = "plan.md", about = "A file that is already there is replaced.", exact = true) { path ->
                    app.scope.launch {
                        val answer = calls.ask("projects.writeFile", buildJsonObject {
                            put("cwd", place.folder)
                            put("relativePath", path)
                            put("contents", text.trimEnd() + "\n")
                        })
                        app.overlays?.toast(answer.trouble(calls.name) ?: "Saved as ${answer.value.text("relativePath") ?: path}")
                    }
                }
            }
        }

    /** Signing in, or turning the server off instead: the card has done its work either way. */
    override fun signIn(card: ThreadCard.SignIn) {
        val live = thread.live ?: return
        val calls = app.phone?.backend?.calls(to.environmentId) ?: return
        app.overlays?.mcpSignIn(calls, McpTarget.OfThread(card.server, to.threadId, card.providerThreadId), { start(Intent(Intent.ACTION_VIEW, Uri.parse(it)).addCategory(Intent.CATEGORY_BROWSABLE)) }) { outcome ->
            live.cards.putAway(card)
            app.overlays?.toast(when (outcome) {
                McpOutcome.SignedIn -> "${card.server} is signed in"
                McpOutcome.TurnedOff -> "${card.server} is off"
                McpOutcome.NotAgain -> "${card.server} is not asked about again"
            })
        }
    }

    private fun terminal() {
        val place = place() ?: return app.overlays?.toast("This thread's folder is not known yet").let { }
        val live = thread.live ?: return
        terminalMenu(app, place, live.worktree, live.projectId)
    }

    private fun git() {
        val place = place() ?: return app.overlays?.toast("This thread's folder is not known yet").let { }
        val live = thread.live ?: return
        app.stack.push(GitFeature.overview(place, live.worktree, live.root, live.projectId))
    }

    private fun pulls() {
        val all = thread.live?.pulls.orEmpty()
        fun open(p: PullLink) {
            app.stack.push(Destination.At(FeatureKey.PullRequests, *p.key.args()))
        }
        when (all.size) {
            0 -> app.overlays?.toast("This thread has no pull request")
            1 -> open(all[0])
            else -> app.overlays?.choose("Pull requests", all.map { Choice(it, "${it.key.repository} #${it.key.number}", it.mark.phase.name, Icons.PullRequest) }) { open(it) }
        }
    }

    /** Of Antigravity only: its helpers' conversations are nowhere else. */
    override val childWork: (((String) -> Unit) -> Unit)?
        get() {
            val live = thread.live?.takeIf { it.isSubagent } ?: return null
            val backend = app.phone?.backend ?: return null
            if (backend.catalog(to.environmentId).driver(live.providerInstanceId) != "antigravity") return null
            val calls = backend.calls(to.environmentId)
            return { show ->
                app.scope.launch {
                    val answer = calls.ask("orchestration.getNativeChildWork", buildJsonObject { put("threadId", to.threadId) }, 60_000)
                    answer.trouble(calls.name)?.let { return@launch app.overlays?.toast(it).let { } }
                    val words = answer.value.list("children").joinToString("\n\n") { c ->
                        val steps = c.list("steps").joinToString("\n\n") { s ->
                            listOfNotNull(s.words("type").lowercase().replace('_', ' '), s.list("toolCalls").joinToString("\n") { "${it.words("name")} ${it.words("input")}" }.ifEmpty { null }, s.text("text")).joinToString("\n")
                        }
                        listOf(c.words("role").ifEmpty { "Subagent" }, c.words("prompt"), steps.ifEmpty { "No transcript yet." }).joinToString("\n\n")
                    }
                    show(words.ifEmpty { "The provider has no record of which helpers this call started." })
                }
            }
        }

    override val settlesItself: Boolean?
        get() = thread.live?.takeIf { !it.isSideChat && app.phone?.backend?.calls(to.environmentId)?.config?.value.at("environment", "capabilities").flag("threadAutoSettleOptOut") }?.settlesItself

    override fun settleItself(on: Boolean) {
        val calls = app.phone?.backend?.calls(to.environmentId) ?: return
        app.scope.launch { app.overlays?.toast(calls.order("thread.auto-settle.set", to.threadId) { put("enabled", on) } ?: if (on) "It settles by itself" else "It stays until you settle it") }
    }

    override val pullRequests: (() -> Unit)?
        get() {
            val live = thread.live ?: return null
            val calls = app.phone?.backend?.calls(to.environmentId) ?: return null
            if (!calls.config.value.at("environment", "capabilities").flag("threadPullRequests")) return null
            return { managePulls(live.pulls, calls) }
        }

    private fun managePulls(all: List<PullLink>, calls: MachineCalls) {
        val overlays = app.overlays ?: return
        val choices = all.map { Choice<PullLink?>(it, "${it.key.repository} #${it.key.number}", if (it.watched) "${it.mark.phase.name}, watched" else it.mark.phase.name, Icons.PullRequest) } + Choice<PullLink?>(null, "Link a pull request", "By its address, or its number in this repository", Icons.Plus)
        overlays.choose("Pull requests", choices) { p ->
            if (p == null) linkPull(calls) else {
                val canWatch = calls.config.value.at("environment", "capabilities").flag("threadPullRequestWatch") && p.mark.phase != PullPhase.Merged && p.mark.phase != PullPhase.Closed
                overlays.choose("${p.key.repository} #${p.key.number}", listOfNotNull(
                    Choice(0, "Open", icon = Icons.PullRequest),
                    if (canWatch) Choice(1, if (p.watched) "Stop watching" else "Watch for changes", if (p.watched) null else "The agent goes on when checks or reviews come in", Icons.Bell) else null,
                    Choice(2, "Copy link", icon = Icons.Copy),
                    Choice(3, if (p.source == "stack") "Dismiss from thread" else "Unlink from thread", icon = Icons.Close),
                )) {
                    when (it) {
                        0 -> app.stack.push(Destination.At(FeatureKey.PullRequests, *p.key.args()))
                        1 -> pullOrder(calls, "thread.pull-request.watch", p.key, if (p.watched) "Not watched any more" else "Watched") { put("watching", !p.watched) }
                        2 -> copy(p.url)
                        else -> pullOrder(calls, "thread.pull-request.unlink", p.key, "Unlinked") { }
                    }
                }
            }
        }
    }

    private fun pullOrder(calls: MachineCalls, type: String, key: PullKey, done: String, more: JsonObjectBuilder.() -> Unit) {
        app.scope.launch {
            val no = calls.order(type, to.threadId) {
                put("host", key.host)
                put("repository", key.repository)
                put("number", key.number)
                more()
            }
            app.overlays?.toast(no ?: done)
        }
    }

    private fun linkPull(calls: MachineCalls) {
        val projectId = thread.live?.projectId.orEmpty()
        app.overlays?.ask("Link a pull request", "Address, or #42", "Link") { typed ->
            val project = app.phone?.backend?.projectList?.value?.firstOrNull { it.environmentId == to.environmentId && it.id == projectId }
            val number = typed.trim().removePrefix("#").toIntOrNull()
            val base = project?.repository?.trimEnd('/')?.takeIf { it.startsWith("http") }
            val url = if (number == null) typed.trim() else if (base == null) "" else "$base/" + (if ("gitlab" in base) "-/merge_requests/" else "pull/") + number
            val key = pullKeyOf(url, to.environmentId, projectId)
            if (key == null) app.overlays?.toast("That is no pull request")
            else pullOrder(calls, "thread.pull-request.link", key, "Linked") {
                put("url", url)
                put("source", "manual")
            }
        }
    }

    override fun openChanges(request: ApprovalRequest) {
        app.stack.push(Destination.Changes(to.environmentId, to.threadId))
    }

    private fun later(what: String) {
        app.overlays?.toast("$what: not built yet")
    }

    override val dictation: Dictation? get() = app.dictation(context)
    override fun sound(model: dev.terncode.feature.composer.model.ModelKey) = app.soundMessages(context, to.environmentId, Drafts.key(to.environmentId, to.threadId), model)
    override val aloud: ReadsAloud = AloudDesk(aloudPlace(to), { app.reads }) { app.aloud(context) }
    override val enterSends: Boolean get() = app.phone?.backend?.prefs?.prefs?.value?.enterSends != false

    @Composable
    override fun Rendered(theme: Theme, page: PageRef, modifier: Modifier) {
        page.homeWidgetId?.let { id -> return HomeWidgetCard(theme, app, to.environmentId, id, modifier) }
        val ref = page.app ?: return RenderedPage(theme, page.attachmentId, { bring(page) }, nested = true, modifier, ::openLink)
        val backend = app.phone?.backend ?: return
        val model = thread.apps.getOrPut(ref.itemId) {
            McpModel(McpPages.of(page, ref), to.threadId, backend.calls(to.environmentId), McpPages(app, context, to.environmentId, to.threadId) { openPage(page) }, app.scope, "Tern ${dev.terncode.BuildConfig.VERSION_NAME}", large = false) { }
        }
        McpAppView(theme, model, modifier, large = false)
    }

    @Composable
    override fun Drawing(theme: Theme, isMath: Boolean, source: String, modifier: Modifier, openSource: () -> Unit, plain: @Composable () -> Unit) {
        val activity = LocalActivity.current ?: return plain()
        Drawing(theme, app.diagrams, activity, isMath, source, modifier, { app.stack.push(Destination.At(FeatureKey.Page, to.environmentId, "", if (isMath) "Formula" else "Diagram", source)) }, openSource, plain)
    }

    private suspend fun bring(page: PageRef): File? = app.phone?.backend?.files?.attachment(to.environmentId, page.attachmentId, page.title)

    override fun openPage(page: PageRef) {
        if (page.homeWidgetId != null) return app.stack.push(Destination.At(FeatureKey.Settings, SettingsPage.Widgets.name)).let { }
        page.app?.let { return app.stack.push(McpPages.at(to.environmentId, to.threadId, page, it)).let { } }
        app.stack.push(Destination.At(FeatureKey.Page, to.environmentId, page.attachmentId, page.title))
    }

    override fun pickFor(requestId: String, questionId: String, kind: PickKind): Boolean {
        val pick = answerPickers ?: return false
        val field = QuestionFiles.key(ThreadKey(to.environmentId, to.threadId), requestId, questionId)
        app.phone?.backend?.attachments?.target(field, to.environmentId)
        pick(field, kind)
        return true
    }

    override fun pickQueued(messageId: String, kind: PickKind): Boolean {
        val pick = answerPickers ?: return false
        pick(QueuedEdit.key(ThreadKey(to.environmentId, to.threadId), messageId), kind)
        return true
    }

    override fun attachText(name: String, text: String, queued: String?) =
        attachPasted(app, queued?.let { QueuedEdit.key(ThreadKey(to.environmentId, to.threadId), it) } ?: Drafts.key(to.environmentId, to.threadId), name, text)

    override fun pick(kind: PickKind, put: (Attachment) -> Unit) {
        if (pickers != null) pickers(kind) else if (!ComposerStart.pick(kind, put)) later(kind.name)
    }

    /** The thread goes to what was sent. */
    override fun sent(message: OutgoingMessage, words: Offset?) {
        TakeOff.from(message.id, words)
        thread.model.jump()
        // In the frame in which the field is empty.
        thread.model.setOutgoing(thread.composer.outgoing.value)
    }
}

/** What leaves the app from a message: plain web and mail addresses. */
private val WEB = Regex("^(https?://|mailto:)", RegexOption.IGNORE_CASE)
