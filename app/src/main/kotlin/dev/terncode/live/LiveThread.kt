package dev.terncode.live

import dev.terncode.calls.Told
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.calls.words
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.sync.CommandOutput
import dev.terncode.feature.thread.sync.changeOf
import dev.terncode.feature.thread.sync.StepDetails
import dev.terncode.feature.thread.sync.SyncView
import dev.terncode.feature.thread.view.LinkedPull
import dev.terncode.feature.thread.view.MachineMark
import dev.terncode.feature.thread.view.Outgoing
import dev.terncode.feature.thread.view.Pictures
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.feature.thread.view.LineAction
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadFrame
import dev.terncode.feature.thread.view.ThreadSource
import dev.terncode.feature.thread.view.ThreadWatcher
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.feature.thread.view.Workspace
import dev.terncode.feature.thread.view.WorkspaceTools
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import dev.terncode.sync.thread.HistoryResult
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One open thread on the sync core. [isNew]: it was just asked for, so that the machine does not know it yet is no loss. */
internal class LiveThread(private val backend: Backend, private val key: ThreadKey, override val tails: TailStore, isNew: Boolean) : ThreadSource, AutoCloseable {
    private val env = key.environmentId
    private val id = key.threadId
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val open = ArrayList<AutoCloseable>()
    private var isClosed = false

    @Volatile
    private var latest: ThreadState = ThreadState.EMPTY

    @Volatile
    private var isActive = false

    /** Also after a start that found the making of the thread still in the outbox. */
    @Volatile
    private var isBeingMade = isNew
    private var seenAt = 0L

    /** T3 threadVisits.ts: showing the thread is one open, which the next visit carries (`opened`); the server ranks search by them. */
    @Volatile
    private var isOpenOwed = true
    private val orders = RunOrders(backend, key, { latest }, ::frameChanged, scope)
    private val queue = QueueOrders(backend, key, scope, { latest }, ::frameChanged)
    private val bars = LiveBars(backend, key, scope, ::frameChanged)
    /** Text that streams leaves the records as they are. */
    private var turnsOf: Any? = null
    private var turns = 0 to 0
    private var agentsOf: Any? = null
    private var pullsOf: Any? = null

    /** Of the thread, the latest first. */
    @Volatile
    var pulls: List<PullLink> = emptyList()
        private set
    private var linked: List<LinkedPull> = emptyList()
    private var agents = 0
    val cards = LiveCards(backend, key)
    private val beside = ThreadBeside(backend, key, scope, ::frameChanged)
    private val frames = MutableStateFlow(makeFrame())
    override val frame: StateFlow<ThreadFrame> get() = frames

    /** The composer's, put in by the screen. */
    override val outgoing: StateFlow<List<Outgoing>> = MutableStateFlow(emptyList())
    override val pictures: Pictures = backend.pictures.of(key.environmentId)
    override val toolIcons = backend.toolIcons(key.environmentId)
    override fun pictureOf(href: String) = dev.terncode.feature.thread.view.PictureMarks.ofMarkdown(href, key.threadId, folder)

    override fun titleOf(threadId: String, environmentId: String?): String? =
        backend.machine(environmentId ?: env)?.shell?.data?.threads?.firstOrNull { it.id == threadId }?.title

    override fun titles(threadId: String, environmentId: String?): Flow<String?> = callbackFlow {
        val handle = backend.inbox.observe { trySend(titleOf(threadId, environmentId)) }
        trySend(titleOf(threadId, environmentId))
        awaitClose { handle.close() }
    }.conflate().distinctUntilChanged()

    init {
        orders.notHeeded = cards::notStopped
        open += cards
        open += beside
        open += bars
        bars.start()
        cards.changed = ::frameChanged
        open += backend.inbox.observe(::rowChanged)
        open += backend.words.observe(::frameChanged)
        backend.on(env, {}) { machine ->
            hold(machine.watch(orders.watcher))
            hold(machine.watch(beside.watcher))
            orders.look(machine)
        }
    }

    /** The model its composer has picked says what the next message hands over. */
    fun follow(composer: StateFlow<dev.terncode.feature.composer.model.ComposerState>) = hold(beside.follow(composer))

    private fun hold(handle: AutoCloseable) {
        val late = synchronized(lock) { isClosed.also { if (!it) open += handle } }
        if (late) handle.close()
    }

    private fun workspace(branch: String): Workspace {
        val data = latest.data
        if (data != null && turnsOf !== data.records) {
            turnsOf = data.records
            turns = LiveChanges.lastTurn(data)
        }
        if (data != null && agentsOf !== data.records.subagents) {
            agentsOf = data.records.subagents
            agents = LiveAgents.active(data.records.subagents)
        }
        if (data != null && pullsOf !== data.thread.pullRequests) {
            pullsOf = data.thread.pullRequests
            pulls = pullLinks(env, data.thread.projectId, data.thread.pullRequests)
            linked = linkedPulls(pulls)
        }
        return Workspace(branch, turns = turns.first, lastFiles = turns.second, tools = WorkspaceTools(pull = pulls.firstOrNull()?.mark, agents = agents, background = cards.background, sideChats = cards.sideChats.size), linked = linked)
    }

    private fun frameChanged() = synchronized(lock) { frames.value = makeFrame() }

    /** That a run has ended may be known of the row only after the thread has said its last word. */
    private fun rowChanged() {
        frameChanged()
        if (isActive && isNew(backend.inbox.row(key))) backend.on(env, {}) { machine -> see(machine) }
    }

    private fun makeFrame(): ThreadFrame {
        val row = backend.inbox.row(key)
        val thread = latest.data?.thread
        val machine = backend.inbox.environment(env)
        val isBehind = machine?.link?.status != LinkStatus.Offline && latest.status != ThreadStatus.Live && latest.status != ThreadStatus.Deleted &&
            // There is nothing to be behind of yet.
            !(isBeingMade && latest.data == null)
        return ThreadFrame(
            thread?.title?.ifEmpty { null } ?: row?.title ?: NewTitles.title(key) ?: "Thread", row?.project?.name ?: thread?.let { backend.projectName(env, it.projectId) } ?: NewTitles.project(key).orEmpty(),
            MachineMark(machine?.name.orEmpty(), machine?.tint ?: 0, machine?.link?.online == true),
            workspace(thread?.branch ?: row?.marks?.branch.orEmpty()), thread?.let { it.pinnedAt != null } ?: (row?.place?.pinned == true), isBehind, orders.marks().let { it.copy(queue = it.queue + queue.marks(), canSend = queue.canSend(), ownTurn = queue.ownTurn(), resume = queue.resume()) },
        ).let { val retry = ThreadStatusWords.retry(backend, env); it.copy(behind = it.behind && retry == null, bars = bars.of(latest.data, it.dock.stop != null).let { b -> cards.setupLine?.let { s -> b.copy(lines = listOf(s) + b.lines) } ?: b }, linkNote = retry, origin = ThreadStatusWords.origin(backend, latest.data), unopened = if (latest.data == null) ThreadStatusWords.unopened(backend, env) else null, sideChats = ThreadStatusWords.sideChats(cards.sideChats), guest = ThreadStatusWords.guest(latest.data), handoff = beside.handoff(latest.data), workflow = beside.workflow) }
    }

    @Volatile
    private var isCaughtUp = false

    override val isLatest: Boolean get() {
        if (isCaughtUp || isBeingMade) return true
        // Without the machine nothing better is coming.
        if (backend.inbox.environment(env)?.link?.status != LinkStatus.Online) return true
        val row = backend.inbox.row(key) ?: return true
        return backend.latest.has(key, row.time.activityAt)
    }

    override fun watch(watcher: ThreadWatcher): AutoCloseable {
        var isOver = false
        var handle: AutoCloseable? = null
        isCaughtUp = false
        backend.on(env, {}) { machine ->
            if (isOver) return@on
            val from = System.nanoTime()
            var isFirst = true
            isBeingMade = isBeingMade || machine.commands(id).any { SentCommands.head(it)?.type.let { type -> type == "thread.create" || type == "thread.fork" } }
            fun look() {
                if (isOver || isCaughtUp) return
                isCaughtUp = machine.hub.session(id)?.isCaughtUp == true
                // One that nothing happened in says nothing.
                if (!isCaughtUp) machine.sync.after(LOOK_MILLIS, ::look)
            }
            handle = machine.hub.watch(id) { state, change ->
                latest = state
                isCaughtUp = isCaughtUp || machine.hub.session(id)?.isCaughtUp == true
                orders.resolveLeft(machine)
                beside.look(machine, state.data)
                frameChanged()
                watcher.changed(view(state), changeOf(change))
                if (isFirst && state.data != null) {
                    isFirst = false
                    Evidence.note("thread_data") { mapOf("thread" to hashOf(id), "status" to state.status, "ms" to (System.nanoTime() - from) / 1_000_000) }
                }
                if (state.status == ThreadStatus.Live) see(machine)
            }
            look()
        }
        return AutoCloseable {
            isOver = true
            // What is kept of it is as new as its row; not when the connection was lost meanwhile.
            if (isCaughtUp && latest.status == ThreadStatus.Live) backend.inbox.row(key)?.let { backend.latest.put(key, it.time.activityAt) }
            backend.on(env, {}) { handle?.close() }
        }.also { synchronized(lock) { open += it } }
    }

    /** A thread that is being made is not gone: the machine has not heard of it yet. */
    private fun view(state: ThreadState) =
        if (isBeingMade && state.data == null && state.status == ThreadStatus.Deleted) SyncView(state, id, ViewPhase.Synchronizing) else SyncView(state, id)

    /** The screen of the thread is in front and there to be seen, or is not. */
    fun active(on: Boolean) {
        isActive = on
        if (on) backend.on(env, {}) { machine -> see(machine) }
    }

    private fun isNew(row: InboxRow?) =
        row != null && (row.place.unread || row.line.kind == LineKind.Failed || row.status?.kind == dev.terncode.feature.inbox.model.RowStatusKind.Woke) && row.time.activityAt > seenAt

    /** Tells the machine that the user has seen what is new. Only when there is something: it is a command like any other. */
    private fun see(machine: Machine) {
        if (!isActive || latest.status != ThreadStatus.Live) return
        val row = backend.inbox.row(key)
        val isNew = isNew(row)
        val opened = isOpenOwed
        if (!isNew && !opened) return
        // An open alone moves no watermark: it says what the machine already has.
        val at = if (isNew) Instant.ofEpochMilli(System.currentTimeMillis()).toString() else backend.inbox.shell(key)?.let { it.lastVisitedAt ?: it.updatedAt } ?: return
        if (isNew) seenAt = row!!.time.activityAt
        isOpenOwed = false
        try {
            machine.submit(Payloads.visit(id, at, opened))
        } catch (_: Exception) {
            // Nothing the user asked for: the row stays unread.
            if (isNew) seenAt = 0
            if (opened) isOpenOwed = true
        }
    }

    override fun dispatch(action: ThreadAction) {
        when (action) {
            ThreadAction.LoadEarlier -> backend.on(env, {}) { it.hub.session(id)?.loadEarlier { } }
            is ThreadAction.LoadThrough -> backend.on(env, {}) { it.hub.session(id)?.loadEarlier(action.messageId) { } }
            is ThreadAction.LoadWork -> backend.on(env, { action.done(false) }) { it.hub.session(id)?.loadWork(action.itemId) { r -> action.done(r !is HistoryResult.Failed) } ?: action.done(false) }
            ThreadAction.Stop -> orders.stop()
            is ThreadAction.EditQueued -> orders.cancel(action.message, keeps = true)
            is ThreadAction.ReviseQueued -> orders.revise(action.message, action.text, action.kept)
            is ThreadAction.Quote -> quote(action.messageId)
            is ThreadAction.RemoveQueued -> orders.cancel(action.message, keeps = false)
            is ThreadAction.SendQueued -> if (action.message.id !in frame.value.dock.queue) queue.send(action.message)
            is ThreadAction.MoveQueued -> if (frame.value.dock.queue.isEmpty()) queue.move(action.message, action.up)
            ThreadAction.Resume -> queue.goOn()
            is ThreadAction.Goal -> bars.goal(action.order, latest.data)
            is ThreadAction.StopAgent -> bars.stopAgent(action.agentId, latest.data)
            is LineAction -> bars.line(action.order)
            is ThreadAction.Pin, ThreadAction.Settle, ThreadAction.Snooze -> backend.inbox.fromThread(key, action)
            ThreadAction.Archive -> backend.inbox.dispatch(InboxAction.Archive(key))
            ThreadAction.Reconnect -> backend.inbox.dispatch(InboxAction.Reconnect(env))
            ThreadAction.TurnOn -> ThreadStatusWords.turnOn(backend, env, scope)
            is ThreadAction.Fork -> fork(action.messageId)
            is ThreadAction.RollBack -> rollBack(action.messageId, action.files)
            // The composer's.
            is ThreadAction.RetrySend, is ThreadAction.TakeBack, is ThreadAction.Discard -> Unit
        }
    }

    val projectId: String get() = latest.data?.thread?.projectId ?: backend.inbox.row(key)?.project?.id.orEmpty()
    val worktree: String get() = latest.data?.thread?.worktreePath.orEmpty()

    /** The project's folder. */
    val root: String get() = backend.projectPath(env, projectId).orEmpty()

    /** Where the thread works. */
    val folder: String get() = latest.data?.thread?.let { it.worktreePath ?: backend.projectPath(env, it.projectId) } ?: backend.inbox.row(key)?.let { backend.projectPath(env, it.project.id) }.orEmpty()

    /** Told with the new thread, as soon as its making is in the outbox. */
    var forked: (ThreadKey) -> Unit = {}

    /** The run whose words these are, or that they started. */
    private fun runOf(messageId: String): Run? {
        val records = latest.data?.records ?: return null
        val message = records.messages.firstOrNull { it.id == messageId }
        return records.runs.firstOrNull { it.id == message?.runId || it.userMessageId == messageId }
    }

    /** After a reply: everything up to it. After the user's own words: everything up to the reply to them, as T3 forks by runs. */
    private fun fork(messageId: String) {
        val run = runOf(messageId) ?: return backend.notice("This part of the thread cannot be forked")
        if (run.status != RunStatus.Completed) return backend.notice("It can be forked when the run is done")
        val to = ThreadKey(env, "thread-${UUID.randomUUID()}")
        val title = "${frames.value.title} fork"
        backend.on(env, { backend.notice("The machine is not there") }) { machine ->
            try {
                machine.submit(Payloads.fork(to.threadId, id, run.id, title))
                forked(to)
            } catch (_: Exception) {
                backend.notice("That could not be saved")
            }
        }
    }

    /** None waits, goes or is done; one that failed can be tried again. */
    val canStartMove: Boolean get() = backend.machine(env)?.shell?.data?.threads?.firstOrNull { it.id == id }?.handoff.let { h -> h == null || h.toString().contains("\"failed\"") }
    /** The folders the agent went into, the latest first, for paths its replies name from there. Any thread. */
    fun workedIn(home: String?): List<String> = LinkPaths.folders(latest.data?.items.orEmpty().mapNotNull { (it as? CommandExecutionItem)?.input }, folder, home)

    /** Where else on the machine a file that a reply names can be. */
    fun places(home: String?) = LinkPlaces(
        projects = { backend.machine(env)?.shell?.data?.projects?.mapNotNull { p -> p.workspaceRoot.takeIf { it.isNotEmpty() && p.id != projectId } }.orEmpty() },
        worked = { workedIn(home) },
        delegates = { ThreadFamilies.worktrees(backend, key) },
    )

    /** The latest turn that changed the file a link names, and its path in that turn's diff. */
    fun changeOf(path: String): Pair<ChangesPart.Turn, String>? {
        val turns = LiveChanges.changedFiles(latest.data ?: return null)
        return LinkPaths.changedIn(turns, path)?.let { (turn, file) -> ChangesPart.Turn(turn.number, turn.count) to file }
    }

    /** The messages as last seen: what their chips point at. */
    val messages: List<dev.terncode.protocol.model.Message> get() = latest.data?.records?.messages.orEmpty()
    val isSubagent: Boolean get() = latest.data?.thread?.lineage?.relationshipToParent == "subagent"
    val providerInstanceId: String get() = latest.data?.thread?.providerInstanceId.orEmpty()
    val settlesItself: Boolean get() = latest.data?.thread?.autoSettleDisabledAt == null
    val isSideChat: Boolean get() = latest.data?.thread?.lineage?.sideChat == true

    /**
     * T3's `response` record (composerContext.ts, assistantCitations.ts): the reply's id and its opening travel, so a long
     * reply costs no more than a short one.
     */
    private fun quote(messageId: String) {
        val item = latest.data?.items?.lastOrNull { it is AssistantMessageItem && it.messageId == messageId } as AssistantMessageItem?
        val text = item?.text?.trim().orEmpty()
        if (item == null || text.isEmpty()) return backend.notice("This reply cannot be quoted yet")
        val cited = text.take(QUOTED)
        val contextId = "response-" + item.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(100)
        val record = buildJsonObject {
            put("version", 1)
            put("contextId", contextId)
            put("label", "Reply: " + headOf(cited).take(60))
            put("kind", "response")
            putJsonObject("citation") {
                put("version", 1)
                put("environmentId", env)
                put("threadId", id)
                put("messageId", messageId)
                put("text", cited)
                put("start", 0)
                put("end", cited.length)
                put("prefix", "")
                put("suffix", text.drop(cited.length).take(SIDE))
            }
            put("itemId", item.id)
        }
        backend.contexts.add(key, ContextPiece(contextId, "Reply: " + headOf(cited).take(28), record))
    }

    /** Where a fork came from: T3's `resolveMergeBackTargetThreadId`. Null for what is no fork. */
    val mergeBackTarget: String? get() {
        val t = latest.data?.thread ?: return null
        if (t.lineage?.relationshipToParent != "fork") return null
        val from = runCatching { t.forkedFrom?.parse() as? kotlinx.serialization.json.JsonObject }.getOrNull()
        fun of(name: String) = (from?.get(name) as? kotlinx.serialization.json.JsonPrimitive)?.content
        return if (of("type") == "run") of("threadId") else t.lineage?.parentThreadId
    }

    /** T3's `resolveLatestMergeBackRun`: the last run that is done or waits, if none after it still works. */
    private fun mergeBackRun(): Run? {
        val runs = latest.data?.records?.runs ?: return null
        val last = runs.filter { it.status == RunStatus.Completed || it.status == RunStatus.Waiting }.maxByOrNull { it.ordinal } ?: return null
        return last.takeIf { runs.none { r -> r.ordinal > last.ordinal && r.status in setOf(RunStatus.Preparing, RunStatus.Starting, RunStatus.Running) } }
    }

    /** Its last turn into the thread it came from, which opens then. */
    fun mergeBack() {
        val target = mergeBackTarget ?: return
        val run = mergeBackRun() ?: return backend.notice("Nothing to bring back yet: the last turn is not done")
        backend.on(env, { backend.notice("The machine is not there") }) { machine ->
            try {
                machine.submit(Payloads.mergeBack(id, target, run.id))
                forked(ThreadKey(env, target))
            } catch (_: Exception) {
                backend.notice("That could not be saved")
            }
        }
    }

    /** Beside this one, with all of it up to the last run that is done. */
    fun startSideChat() {
        val to = ThreadKey(env, "thread-${UUID.randomUUID()}")
        backend.on(env, { backend.notice("The machine is not there") }) { machine ->
            try {
                machine.submit(Payloads.fork(to.threadId, id, null, "Side chat", sideChat = true))
                forked(to)
            } catch (_: Exception) {
                backend.notice("That could not be saved")
            }
        }
    }

    /** The link that lets somebody in, as the thread has it. */
    val guestShare: JsonElement? get() = latest.data?.thread?.guestShare?.let { runCatching { it.parse() }.getOrNull() }

    /** To the end of the run before the user's words, or of the run whose reply it is. */
    private fun rollBack(messageId: String, files: Boolean) {
        val data = latest.data ?: return
        val run = runOf(messageId) ?: return backend.notice("There is no way back to here")
        val ordinal = if (run.userMessageId == messageId) run.ordinal - 1 else run.ordinal
        val found = RewindPoint.find(data.records.checkpoints, data.records.checkpointScopes, ordinal)
        RewindPoint.refusal(found, files)?.let { return backend.notice(it) }
        val point = found ?: return
        scope.launch {
            val trouble = backend.calls(env).order("checkpoint.rollback", id) {
                put("scopeId", point.scopeId)
                put("checkpointId", point.id)
                if (!files) put("restoreFiles", false)
            }
            if (trouble != null) backend.notice("Not rolled back: $trouble")
        }
    }

    fun rename(title: String) = backend.inbox.rename(key, title)

    private fun streams() = backend.calls(env).config.value.at("environment", "capabilities").flag("commandOutputStreaming")

    private fun followOutput(itemId: String, tell: (StepContent) -> Unit, isOver: () -> Boolean, fallback: () -> Unit) = scope.launch {
        val all = CommandOutput()
        var log: String? = null
        tell(StepContent.Waiting)
        backend.calls(env).follow("orchestration.subscribeCommandOutput", buildJsonObject {
            put("threadId", id)
            put("itemId", itemId)
        }).conflateFrames().collect { frames ->
            for (f in frames) if (f.text("kind") == "replace") all.replace(f.words("text"), f.flag("truncated")) else all.append(f.words("text"), f.flag("truncated"))
            if (isOver() || frames.isEmpty()) return@collect
            val text = all.toString()
            frames.lastOrNull { it.text("kind") == "replace" || it.text("savedOutputPath") != null }?.let { log = it.text("savedOutputPath") }
            tell(StepContent.Output(if (all.isCut) "…\n$text" else text, log = log))
        }
        // Refused, or gone: what the thread itself knows.
        if (!isOver()) fallback()
    }

    /** What came within one moment, together: the text is made anew once for all of it. */
    private fun Flow<Told>.conflateFrames(): Flow<List<JsonElement>> = channelFlow {
        val waiting = ArrayList<JsonElement>()
        val wake = Channel<Unit>(Channel.CONFLATED)
        launch {
            this@conflateFrames.collect { t ->
                if (t is Told.Began) synchronized(waiting) { waiting.clear() } else if (t is Told.Value) synchronized(waiting) { waiting += t.value }
                wake.trySend(Unit)
            }
            wake.close()
        }
        for (x in wake) {
            val now = synchronized(waiting) { waiting.toList().also { waiting.clear() } }
            send(now)
            delay(80)
        }
    }

    override fun detail(itemId: String, tell: (StepContent) -> Unit): AutoCloseable {
        var isOver = false
        var stop: () -> Unit = {}
        var handle: AutoCloseable? = null
        backend.on(env, { tell(StepContent.Failed("The machine is not there")) }) { machine ->
            if (isOver) return@on
            var last: TurnItem? = null
            var output: Job? = null
            stop = { output?.cancel() }
            handle = machine.hub.watch(id) { state, _ ->
                val item = state.data?.items?.lastOrNull { it.id == itemId }
                if (isOver || item == null || item === last) return@watch
                last = item
                // A command that runs is told of as it goes, until it is done.
                if (item is CommandExecutionItem && StepDetails.isActive(item) && streams()) {
                    // What a stream that is let go of still says comes to nobody.
                    if (output == null) {
                        lateinit var mine: Job
                        mine = followOutput(itemId, tell, { isOver || output !== mine }) { machine.post { if (!isOver && output === mine) StepDetails.known(item)?.let(tell) } }
                        output = mine
                    }
                    return@watch
                }
                output?.cancel()
                output = null
                val known = StepDetails.known(item)
                if (known != null) return@watch tell(known)
                tell(StepContent.Waiting)
                if (!machine.isOnline) return@watch tell(StepContent.Failed("The machine is not there"))
                machine.turnItem(id, itemId) { answer -> if (!isOver && last === item) tell(StepDetails.answered(answer)) }
            }
        }
        return AutoCloseable {
            isOver = true
            backend.on(env, {}) {
                handle?.close()
                stop()
            }
        }
    }

    override fun close() {
        val all = synchronized(lock) {
            isClosed = true
            open.toList().also { open.clear() }
        }
        all.forEach(AutoCloseable::close)
    }
}

/** The first words of a reply, without the marks of Markdown before them. */
private fun headOf(text: String): String = text.lineSequence().map { it.trim().trimStart('#', '>', '*', '-', '+', ' ', '`') }.firstOrNull { it.isNotEmpty() }.orEmpty()

/** Of a reply that is quoted: its opening, and a few characters after it, as T3 keeps them (at most 8000 and 32). */
private const val QUOTED = 2_000
private const val LOOK_MILLIS = 50L
private const val SIDE = 32
