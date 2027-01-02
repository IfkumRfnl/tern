package dev.terncode.feature.thread

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.paneWidth
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.thread.model.Follow
import dev.terncode.feature.thread.model.PageRef
import dev.terncode.feature.thread.text.Look
import dev.terncode.feature.thread.text.StreamHint
import dev.terncode.feature.thread.ui.BarActions
import dev.terncode.feature.thread.ui.BarState
import dev.terncode.feature.thread.ui.FlightLayer
import dev.terncode.feature.thread.ui.JumpButton
import dev.terncode.feature.thread.ui.MessageActions
import dev.terncode.feature.thread.ui.PageHost
import dev.terncode.feature.thread.ui.Pages
import dev.terncode.feature.thread.ui.PictureAct
import dev.terncode.feature.thread.ui.GuestBar
import dev.terncode.feature.thread.ui.QueueChips
import dev.terncode.feature.thread.ui.SideChatsRow
import dev.terncode.feature.thread.ui.StatusBar
import dev.terncode.feature.thread.ui.StatusLineRow
import dev.terncode.feature.thread.ui.lineOpener
import dev.terncode.feature.thread.view.LineAction
import dev.terncode.feature.thread.ui.ThreadBar
import dev.terncode.feature.thread.ui.ThreadList
import dev.terncode.feature.thread.ui.WorkspaceSheet
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.WorkspaceTool
import dev.terncode.markdown.Target
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** The app around the thread: what it cannot do itself. Main thread. */
interface ThreadHost : dev.terncode.feature.thread.ui.HandoffNames {
    fun back()
    fun copy(text: String)
    fun share(text: String)
    fun shareThread()
    fun copyLink()
    fun rename()

    /** The threads that this captain runs. */
    fun openThreads() = Unit

    /** The captain that runs this thread. */
    fun openCaptain(captain: dev.terncode.feature.thread.model.CaptainBar) = Unit

    /** Out of the hands of [captain]: the thread is the user's own again. */
    fun leaveCaptain(captain: dev.terncode.feature.thread.model.CaptainBar) = Unit

    /** Of another machine: nothing can be done with it here. */
    val readOnly: Boolean get() = false

    /** A card above the composer says that a usage limit ended the run. */
    @Composable
    fun saysLimit(): Boolean = false

    /** A conversation beside this one, which knows what this one knew. Null where there can be none. */
    val sideChat: (() -> Unit)? get() = null

    /** For a fork: its last turn goes back into the thread it came from. */
    val mergeBack: (() -> Unit)? get() = null

    /** Writes a plan into the folder the thread works in. Null where there is none. */
    val savePlan: ((String) -> Unit)? get() = null

    /** Null when this is no side chat. */
    val deleteSideChat: (() -> Unit)? get() = null

    /** Has the thread go on on another machine. Null where it cannot. */
    val move: (() -> Unit)? get() = null

    /** Makes a project of a thread that has none. Null where it has one, or cannot. */
    val makeProject: (() -> Unit)? get() = null

    /**
     * Pin, Snooze and Settle as the thread stands now (T3 `threadTitleActions`), for a menu that opened at [at]; [leave] goes
     * back to the list. Null: the menu has its own.
     */
    fun triage(at: androidx.compose.ui.geometry.Rect, leave: () -> Unit): List<dev.terncode.design.overlay.MenuItem>? = null

    /** Whether it settles by itself; null where that cannot be chosen. */
    val settlesItself: Boolean? get() = null
    fun settleItself(on: Boolean) = Unit

    /** What the agent's own helpers did, in words. Null where only the thread itself tells. */
    val childWork: (((String) -> Unit) -> Unit)? get() = null

    /** Which pull requests are the thread's. Null where that cannot be changed. */
    val pullRequests: (() -> Unit)? get() = null

    /** Reads the replies aloud. Null where nobody does. */
    val aloud: dev.terncode.feature.thread.view.ReadsAloud? get() = null

    /** Null when the machine does not let guests in. */
    val guests: (() -> Unit)? get() = null

    /** The thread's folder in Devin on its machine (T3 "Open in Devin"); null where the machine has no Devin. */
    val openInDevin: (() -> Unit)? get() = null

    /** The machines in settings (T3 "Connections"), and pairing a new one ("Add environment"). */
    fun openConnections() = Unit

    fun addMachine() = Unit

    /** A side chat of the row above the composer, after the user agreed; and the guest link's end. */
    fun deleteSideChat(id: String, title: String) = Unit

    fun stopGuestShare() = Unit

    /** A link that starts a new task with [prompt] (T3 "Copy prompt link"); null where it cannot be one. */
    fun promptLink(prompt: String): String? = null

    /** A Codex template's prompt, put at the end of the draft. */
    fun useTemplate(prompt: String) = Unit

    /** A web or mail address, as it was written in a message. */
    fun openLink(address: String)

    /** Something of T3's own, or an address that the app itself has to make sense of (a file). */
    fun openMention(target: Target)

    /** A long press on a link of a reply: T3's menu of that chip (a file, a thread, the machine's own address). Null: the message's menu. */
    fun linkMenu(target: Target): List<dev.terncode.design.overlay.MenuItem>? = null

    /** Whether a passage of a reply can be cited into the draft. */
    val cites: Boolean get() = false

    /** How far the machine's clock runs ahead of the phone's, in ms, for the live timers (T3 toServerClock). */
    val clockAhead: Long get() = 0

    /** What the machine calls a model that a message names; null: it has none such. */
    fun modelName(instance: String, model: String): String? = null

    /** The sheet of the thread's worktree setup. */
    fun openSetup() = Unit

    /** The account an agent runs on, where its kind has more than one. */
    fun account(agent: dev.terncode.feature.thread.model.AgentCard): dev.terncode.design.icons.AccountBadge? = null

    /** A queued message is edited in the composer; false: in a dialog. */
    /** [save] hears the new words and, when the user removed one, the ids of the files that stay. */
    fun editQueued(message: dev.terncode.feature.thread.view.Queued, save: (String, List<String>?) -> Unit): Boolean = false

    /** Puts the quote into the draft where its cursor is; false: the message would be too long (T3 handleCiteAssistantText). */
    fun cite(quote: dev.terncode.feature.thread.model.Quote): Boolean = false
    fun openAttachment(file: AttachmentMark)

    /** Saves, shares or copies a picture of a message. */
    fun picture(file: AttachmentMark, act: PictureAct) = Unit
    fun open(tool: WorkspaceTool)

    /** One of the thread's pull requests, by its address ([dev.terncode.feature.thread.view.LinkedPull.url]). */
    fun openPull(url: String) = open(WorkspaceTool.PullRequest)

    /** A page that an agent made, as it stands in the thread. */
    @Composable
    fun Rendered(theme: Theme, page: PageRef, modifier: Modifier) = Unit

    /** A diagram or a formula. [plain]: its source, [openSource]: the same as large as the screen. */
    @Composable
    fun Drawing(theme: Theme, isMath: Boolean, source: String, modifier: Modifier, openSource: () -> Unit, plain: @Composable () -> Unit) = plain()

    /** As large as the screen. */
    fun openPage(page: PageRef) = Unit
}

/** What stands at the bottom; [queue], above the composer, and [crown], its first row, are the parts of it that belong to the thread. */
typealias ThreadDockSlot = @Composable (modifier: Modifier, queue: @Composable () -> Unit, crown: @Composable () -> Unit) -> Unit

/**
 * The thread: its bar, its timeline and what is docked below it. Everything that lasts is in [model]. [over] floats above
 * the timeline, under the thread's own pages. [inPlace]: it takes the place of the screen it was started from, whose
 * composer stands where this one does: what is around the composer comes over it softly, and nothing else moves.
 */
@Composable
fun ThreadScreen(theme: Theme, model: ThreadModel, overlays: Overlays, host: ThreadHost, active: State<Boolean>, over: @Composable () -> Unit = {}, inPlace: Boolean = false, dock: ThreadDockSlot) {
    androidx.compose.runtime.CompositionLocalProvider(dev.terncode.feature.thread.ui.LocalClockAhead provides host.clockAhead, dev.terncode.feature.thread.ui.LocalAccounts provides host::account, dev.terncode.feature.thread.ui.LocalHandoffNames provides host) { ScreenBody(theme, model, overlays, host, active, over, inPlace, dock) }
}

@Composable
private fun ScreenBody(theme: Theme, model: ThreadModel, overlays: Overlays, host: ThreadHost, active: State<Boolean>, over: @Composable () -> Unit, inPlace: Boolean, dock: ThreadDockSlot) {
    Looks(theme, model)
    Lifetime(model, active, host.saysLimit())
    val scope = rememberCoroutineScope()
    val pages = remember(model) { Pages() }
    val bar = remember(model) { BarState() }
    val actions = remember(model, overlays, host) { MessageActions(model, overlays, host, pages) }
    val frame by model.source.frame.collectAsState()
    var themeNow by remember { mutableStateOf(theme) }
    SideEffect { themeNow = theme }
    val bars = remember(model, overlays, host, scope) {
        ScreenBar(model, overlays, host, actions, scope) { tool, pull ->
            WorkspaceSheet(themeNow, model.source.frame.collectAsState().value, tool, pull)
        }
    }
    var docked by remember { mutableIntStateOf(0) }
    LaunchedEffect(active.value, docked) { if (active.value) overlays.dockHeight = docked }
    val ground = remember { Animatable(if (inPlace) 0f else 1f) }
    LaunchedEffect(ground) { ground.animateTo(1f, tween(ThreadScreenMotion.IN_PLACE_MS, easing = Motion.ease)) }
    Box(Modifier.fillMaxSize().drawBehind { drawRect(theme.bg.base, alpha = ground.value) }) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                ThreadList(theme, model, bar, actions, host) { line -> StatusLineRow(theme, line, host.readOnly, lineOpener(model, overlays, host, line)) { model.send(LineAction(line.order)) } }
                if (model.offersJump) {
                    JumpButton(theme, model.missed, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp)) { bars.jump() }
                }
            }
            dock(Modifier.onSizeChanged { docked = it.height }, { SideChatsRow(theme, model, overlays, host); GuestBar(theme, model, overlays, host); QueueChips(theme, model, overlays, host::editQueued, host::modelName) }) {
                StatusBar(theme, model, overlays, host)
            }
        }
        FlightLayer(model)
        Box(Modifier.graphicsLayer { alpha = ground.value }) { ThreadBar(theme, frame, bar, frame.behind, { model.list.canScrollBackward }, bars) }
        over()
        PageHost(theme, model, pages, host)
    }
}

object ThreadScreenMotion {
    const val IN_PLACE_MS = 180
}

/** The paints and sizes of this window. They are there before the first item is. */
@Composable
private fun Looks(theme: Theme, model: ThreadModel) {
    val width = paneWidth()
    val density = LocalDensity.current
    val res = LocalResources.current
    if (width > 0 && model.renderer.look?.isFor(theme, density, width) != true) model.look(Look(theme, density, width, res))
}

/** Streams into the model while the screen is there, and keeps what is shown when the app goes. */
@Composable
private fun Lifetime(model: ThreadModel, active: State<Boolean>, saysLimit: Boolean) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(model) { model.source.outgoing.collect { model.setOutgoing(it) } }
    LaunchedEffect(model, saysLimit) { model.source.frame.map { it.dock.resume?.limited }.distinctUntilChanged().collect { model.setLimited(if (saysLimit) it else null) } }
    DisposableEffect(model, owner, context) {
        val hint = StreamHint(context)
        model.onStreamed = { if (active.value) hint.updated() }
        model.ticks.tick = { if (active.value) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick) }
        val watch = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> model.renderer.started()
                Lifecycle.Event.ON_STOP -> {
                    hint.close()
                    model.renderer.stopped()
                    model.keep()
                }
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(watch)
        onDispose {
            owner.lifecycle.removeObserver(watch)
            hint.close()
            model.onStreamed = {}
            model.ticks.tick = {}
        }
    }
    LaunchedEffect(model) { snapshotFlow { active.value }.collect { if (!it) model.keep() } }
}

private class ScreenBar(
    private val model: ThreadModel,
    private val overlays: Overlays,
    private val host: ThreadHost,
    private val actions: MessageActions,
    private val scope: CoroutineScope,
    private val sheet: @Composable ((WorkspaceTool) -> Unit, (String) -> Unit) -> Unit,
) : BarActions {
    override fun back() = host.back()

    override fun title() {
        if (model.size == 0) return
        model.follow.moved(-1f, Float.MAX_VALUE)
        model.readFollow()
        scope.launch {
            // A long way is a jump: nobody reads what flies by.
            if (model.list.firstVisibleItemIndex > NEAR) model.list.scrollToItem(0) else model.list.animateScrollToItem(0)
        }
    }

    override fun workspace() {
        lateinit var close: () -> Unit
        val state = overlays.openSheet("Workspace") {
            sheet({ tool ->
                close()
                host.open(tool)
            }) { url ->
                close()
                host.openPull(url)
            }
        }
        close = state::close
    }

    override fun more(at: Anchor) = if (host.readOnly) Unit else actions.threadMenu(at, model.source.frame.value.pinned) { host.back() }

    fun jump() {
        model.jump()
    }

    private companion object {
        const val NEAR = 20
    }
}
