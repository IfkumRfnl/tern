package dev.terncode.live

import dev.terncode.feature.composer.model.CompactOffer
import dev.terncode.feature.composer.model.ContextChip
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SideCommands
import dev.terncode.feature.composer.model.hasNoWords
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.FollowUp
import dev.terncode.feature.composer.model.ForkCommand
import dev.terncode.feature.composer.model.MentionHits
import dev.terncode.feature.composer.model.ModelCommand
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.RunActivity
import dev.terncode.feature.composer.model.RunSettings
import dev.terncode.feature.composer.model.ReachPhase
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.SecretCommand
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.SlashCommand
import dev.terncode.feature.composer.model.Suggestions
import dev.terncode.feature.composer.model.ThreadReach
import dev.terncode.feature.composer.model.ThreadSide
import dev.terncode.feature.composer.model.stands
import dev.terncode.feature.composer.model.trimMessageText
import dev.terncode.feature.composer.sync.ModelRules
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.SendWeather
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.thread.ThreadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The run that goes on, if one does. */
internal fun activeRun(runs: List<Run>): Run? = runs.lastOrNull { it.status == RunStatus.Preparing || it.status == RunStatus.Starting || it.status == RunStatus.Running || it.status == RunStatus.Waiting }

/**
 * The composer of one thread on the sync core. What the main thread does is in [state] when [dispatch] returns; what the
 * machine says comes from its sync thread. Both change the parts below under one lock and then make the state anew, which
 * is a few objects.
 */
internal class LiveComposer(private val backend: Backend, private val key: ThreadKey, private val patience: Long = LONG) : ComposerSource, AutoCloseable {
    private val env = key.environmentId
    private val id = key.threadId
    private val draftKey = Drafts.key(env, id)
    private val lock = Any()

    // Of the phone.
    /** Picked here and not yet the thread's: on the disk too, so that a process that dies does not lose it (T3's composer drafts). */
    private var model: ModelSelection? = backend.keep[key].model
        set(value) {
            field = value
            backend.keep.model(key, value)
        }
    private var access: Access? = null
    private var isFresh = false
    private var editing: String? = null

    /** For the next send of this thread only. */
    private var keepsAll = false
    private var lastWhy = ""

    /** The screen opens a thread this composer started: a side chat of `/side`. */
    var opened: (ThreadKey) -> Unit = {}

    private val sends = backend.sends(key)
    private val orders = MessageOrders(backend, sends, ::forget)
    private var draft = backend.drafts[draftKey]
    private var hits: MentionHits? = null
    private val mentions = MentionDesk(backend) { found -> change { hits = found } }

    private val desk = ComposerDesk(backend)
    private val suggestions = PromptSuggestions(backend, key, ::publish)
    private val latest = LatestFork(backend, key)

    private val answers = ComposerAnswers(backend, key, { synchronized(lock) { thread.takeIf { it.isLive && isOnline }?.requests } }, ::change) { items = it }

    /** T3 sends an approval before what it asks for: it is not shown empty in between. Those that were waited for, and those that have none. */
    private val awaited = HashSet<String>()
    private val shownWordless = HashSet<String>()

    // Of the machine.
    private var catalog = ServerCatalog.EMPTY
    private var isOnline = false
    private var thread = ComposerSeen()
    private var items: List<OutboxItem> = emptyList()
    private var isOutboxSeen = false
    private var accessCommand: String? = null
    private val steering = Steering()

    /** The thread as the machine last told it: what the offer to compact is read from. */
    private var data: dev.terncode.sync.thread.ThreadData? = null
    private var recheck: dev.terncode.sync.Cancellable? = null

    /** Since when a message has been uncertain on a connection that stands. */
    private val uncertainSince = HashMap<String, Long>()

    // Initialize all state before building the first frame. A watch can call back as soon as it is registered.
    private val flow = MutableStateFlow(build())
    private val open = ArrayList<AutoCloseable>()
    private var isClosed = false
    override val state: StateFlow<ComposerState> get() = flow

    init {
        open += backend.choices.observe(::publish)
        open += backend.inbox.observe(::rowChanged)
        open += backend.words.observe(::publish)
        open += sends.observe(::publish)
        open += backend.attachments.observe(::publish)
        open += backend.contexts.observe(::publish)
        open += backend.workspaces.observe(::publish)
        backend.attachments.target(draftKey, env)
        // An edit does not outlive its screen, so nothing may stand in its field yet.
        backend.attachments.sweep(QueuedEdit.prefix(key))
        backend.on(env, {}) { machine ->
            val feed = Feed()
            hold(machine.watch(feed))
            val now = SentCommands.read(machine.commands(id))
            change {
                catalog = machine.catalog
                isOnline = machine.isOnline
                items = now
                isOutboxSeen = true
            }
            hold(machine.hub.watch(id) { state, _ -> threadChanged(machine, state) })
        }
    }

    private fun hold(handle: AutoCloseable) {
        val late = synchronized(lock) { isClosed.also { if (!it) open += handle } }
        if (late) handle.close()
    }

    /** Main thread. */
    override fun close() {
        mentions.close()
        desk.close()
        suggestions.close()
        val all = synchronized(lock) {
            isClosed = true
            open.toList().also { open.clear() }
        }
        backend.on(env, { all.forEach(AutoCloseable::close) }) { all.forEach(AutoCloseable::close) }
    }

    private inner class Feed : MachineWatcher {
        override fun status(machine: Machine) {
            change {
                isOnline = machine.isOnline
                uncertainSince.clear()
            }
            watchUncertain(machine)
        }

        override fun catalog(machine: Machine) {
            change { catalog = machine.catalog }
            listen()
        }

        override fun command(machine: Machine, threadId: String, commandId: String) {
            if (threadId != id) return
            val now = SentCommands.read(machine.commands(id))
            val refused = accessCommand == commandId && machine.commandStatus(commandId) in ENDED
            sends.settled(now.mapNotNullTo(HashSet()) { it.command.messageId })
            change {
                items = now
                if (refused) access = null
                if (accessCommand == commandId && machine.commandStatus(commandId) == null) accessCommand = null
            }
            watchUncertain(machine)
        }
    }

    /** After a while of looking without a proof the user may have the same message sent again. Sync thread. */
    private fun watchUncertain(machine: Machine) {
        val uncertain = if (machine.isOnline) items.filter { it.status == OutboxStatus.Unknown }.map { it.command.messageId ?: it.command.commandId }.toSet() else emptySet()
        val new = synchronized(lock) {
            uncertainSince.keys.retainAll(uncertain)
            uncertain.filter { uncertainSince.putIfAbsent(it, System.currentTimeMillis()) == null }
        }
        if (new.isNotEmpty()) machine.sync.after(patience + 100) { publish() }
    }

    private fun listen() = suggestions.listen(synchronized(lock) { !isClosed && thread.hasRuns && PromptSuggestions.isOn(catalog) })

    private fun change(f: () -> Unit) {
        synchronized(lock) {
            f()
            flow.value = build()
        }
    }

    private fun publish() = change { }

    /** Title and project of the row are in the line of a request. */
    private fun rowChanged() = publish()

    private val isSideChat: Boolean get() = data?.thread?.lineage?.sideChat == true

    /** The question of `/side` or `/btw`, or null for any other message. */
    private fun sideQuestion(text: String): String? = SIDE.find(text)?.let { trimMessageText(text.substring(it.range.last + 1)) }

    /** As T3 does it: a side chat of everything up to now, and the question as its first message. */
    private fun startSide(message: OutgoingMessage, question: String) {
        if (question.isEmpty() && message.attachments.isEmpty()) return backend.notice("Type the question after /side, then send it")
        val to = ThreadKey(env, "thread-${java.util.UUID.randomUUID()}")
        val files = backend.attachments.take(draftKey, message.id, message.attachments, env, waits = true)
        backend.sends(to).launch(Payloads.fork(to.threadId, id, null, "Side chat", sideChat = true), message.copy(draft = Draft(question), attachments = files), from = draftKey)
        opened(to)
    }

    private fun threadChanged(machine: Machine, state: ThreadState) {
        val data = state.data
        // The cache goes while the thread is looked at: the offer comes then.
        recheck?.cancel()
        recheck = data?.let(ResumeCompaction::expiresAt)?.let { at -> at - System.currentTimeMillis() }?.takeIf { it > 0 }?.let { wait -> machine.sync.after(wait + 1_000) { publish() } }
        val next = ComposerSeen.of(backend, key, state, steering)
        if (data != null && this.data == null) ResumeCompaction.snapshot(data).let { s ->
            // Numbers only: why the offer to compact comes or not.
            Evidence.note("context") { mapOf("used" to (s?.used ?: -1), "max" to (s?.max ?: -1), "quietMin" to (s?.let { (System.currentTimeMillis() - it.updatedAt) / 60_000 } ?: -1), "ttlMin" to (s?.cacheTtl?.div(60_000) ?: -1), "driver" to catalog.driver(data.thread.modelSelection.instanceId).orEmpty()) }
        }
        data?.let(::dropAnswered)
        change {
            thread = next
            this.data = data
            // The machine has it: from now on its word counts.
            if (next.run?.model == model) model = null
            if (next.run?.access == access) access = null
        }
        listen()
        for (request in next.requests) if (isWordless(request) && awaited.add(request.id)) machine.sync.after(WORDS_COME) { change { shownWordless += request.id } }
    }

    private fun isWordless(r: PendingRequest) = r is ApprovalRequest && hasNoWords(r)

    private fun build(): ComposerState {
        val row = backend.inbox.row(key)
        val defaults = backend.choices.defaults(env, catalog)
        val base = thread.run ?: defaults
        val run = RunSettings(model ?: base.model, access ?: base.access)
        val switching = if (thread.hasRuns) ProviderSwitch.Handoff else ProviderSwitch.Free
        val machine = backend.inbox.environment(env)?.name.orEmpty()
        val weather = SendWeather(isOnline, machine) { m -> uncertainSince[m]?.let { System.currentTimeMillis() - it >= patience } == true }
        val sent = SentCommands.messages(items, weather, thread.interactionMode)
        val ids = sent.mapTo(HashSet()) { it.id }
        val outgoing = sent.map { withFiles(keepDraft(it)) } + (if (isOutboxSeen) sends.waiting else sends.all).filter { it.id !in ids }.map(::withFiles)
        val secrets = desk.room(env)
        return ComposerState(
            id, false, run, defaults, models(run, switching, row?.project?.id),
            RunActivity(thread.isRunning, thread.canSteer, followUp = if (backend.prefs.prefs.value.steers) FollowUp.Steer else FollowUp.Queue),
            Suggestions(listOf(ModelCommand) + (if (isSideChat) emptyList() else SideCommands) + ownCommands(secrets != null) + LocalCommands.commands(commandsOf(run.model.instanceId).filterNot { it.name.equals(ForkCommand.name, ignoreCase = true) }, freshOffered()), skillsOf(run.model.instanceId), hits),
            ThreadSide(
                request(), outgoing, draft, backend.attachments[draftKey],
                listOf(row?.project?.name.orEmpty(), machine).filter { it.isNotEmpty() }.joinToString(" on ").let { if (it.isEmpty()) "" else "in $it" }, thread.interactionMode,
                ThreadReach(if (!isOnline) ReachPhase.Away else if (thread.isLive) ReachPhase.Live else ReachPhase.Behind, machine), backend.words.next(draftKey),
                compactTokens(run.model.instanceId)?.let { CompactOffer(it, keepsAll) },
                backend.contexts.chips(key).map { ContextChip(it.id, it.label) },
                thread.subagent,
                fresh = isFresh && freshOffered(),
                suggestion = if (outgoing.isEmpty()) suggestion() else null,
                secrets = secrets,
                unanswered = unanswered(),
                answers = backend.keep[key].answers,
                editFiles = editing?.let { backend.attachments[QueuedEdit.key(key, it)] }.orEmpty(),
            ),
        )
    }

    /** What the picker offers here: not a provider the project may not use, nor an access that cannot be had. */
    private fun models(run: RunSettings, switching: ProviderSwitch, projectId: String?) = backend.choices.models(env, catalog, switching).let { m ->
        val own = catalog.withFolderModels(m.catalog, run.model.instanceId, backend.workspaces.of(env, run.model.instanceId, thread.folder)?.models)
        val barred = ModelRules.refusal(catalog.whole, run.model.instanceId, projectId, run.model.model)
        m.copy(catalog = ModelRules.forProject(own, catalog.whole, projectId), modelRefused = isOnline && !thread.isArchived && barred != null, accessDenied = AccessLimits.denied(backend, env, run.model.instanceId, thread.folder.orEmpty(), ::publish), refused = SendRefusal.ARCHIVED.takeIf { thread.isArchived } ?: SendRefusal.of(backend, env, run, barred))
    }

    /** The folder's own lists, which the configuration leaves out (WorkspaceCatalogs), else the machine's. */
    private fun commandsOf(instanceId: String) = backend.workspaces.of(env, instanceId, thread.folder)?.commands ?: catalog.commands(instanceId)

    /** T3's own; a provider's `/fork` would fork a session T3 does not know of. */
    private fun ownCommands(keepsSecrets: Boolean): List<SlashCommand> =
        listOfNotNull(ForkCommand.takeIf { latest.target(data) != null }, SecretCommand.takeIf { keepsSecrets })

    /** Not while anything waits or goes on: what was sent last is no run yet, and the old words would come back until it is. */
    private fun suggestion(): String? {
        val runs = data?.records?.runs ?: return null
        if (thread.isRunning || isFresh || runs.any { it.status == RunStatus.Queued }) return null
        return PromptSuggestions.offered(suggestions.said, runs, backend.inbox.shell(key)?.latestRunId)
    }

    /** Questions that closed with no answer from anywhere: stopped, expired or dismissed. */
    private fun unanswered(): Set<String> = data?.records?.requests.orEmpty().filter { r ->
        r.kind == "user_input" && r.status != RequestStatus.Pending && r.status != RequestStatus.Unknown && r.answers == null &&
            !SentCommands.answered(items, r.id, isOnline).stands && answers.taps[r.id]?.stands != true
    }.mapTo(HashSet()) { it.id }

    private fun freshOffered() = LocalCommands.freshOffered(backend, env, thread.hasRuns, thread.requests.isNotEmpty())

    private fun skillsOf(instanceId: String) = backend.workspaces.of(env, instanceId, thread.folder)?.skills ?: catalog.skills(instanceId)

    private fun compactTokens(instanceId: String): Long? {
        val d = data ?: return null
        val idle = isOnline && thread.isLive && !thread.isRunning && sends.waiting.isEmpty() && items.none { it.status == OutboxStatus.Queued || it.status == OutboxStatus.InFlight }
        val (tokens, why) = ResumeCompaction.decide(d, instanceId, catalog, commandsOf(instanceId), idle, System.currentTimeMillis())
        if (why != lastWhy) {
            lastWhy = why
            Evidence.note("compact") { mapOf("why" to why, "online" to isOnline, "live" to thread.isLive, "running" to thread.isRunning) }
        }
        return tokens
    }

    /** The bubble of a message that was sent here keeps its words as they were typed. */
    private fun keepDraft(m: OutgoingMessage): OutgoingMessage = sends.typed(m.id)?.let { m.copy(draft = it.draft, attachments = it.attachments) } ?: m

    /** Its files as they are now, and how far they are while the message waits for them. */
    private fun withFiles(m: OutgoingMessage): OutgoingMessage {
        val files = backend.attachments.of(m.id)
        if (files.isEmpty()) return m
        val note = when (m.state) {
            SendState.Sending -> UploadWords.of(files)
            // A thread that is not made yet: the machine may well be there.
            SendState.Waiting -> UploadWords.waiting(files).takeIf { MachineWait.online(backend, env) }
            else -> null
        }
        return m.copy(attachments = files, note = note ?: m.note)
    }

    /** The first that asks for something; one whose answer is on its way only while there is no other. */
    private fun request(): PendingRequest? {
        val all = thread.requests.filterNot { isWordless(it) && it.id !in shownWordless }.map(::withAnswer).filter { it.answered != AnswerState.Sent }
        return all.firstOrNull { it.answered != AnswerState.Sending } ?: all.firstOrNull()
    }

    private fun withAnswer(r: PendingRequest): PendingRequest {
        val stored = SentCommands.answered(items, r.id, isOnline)
        val answered = if (stored.stands) stored else answers.taps[r.id] ?: stored
        return when (r) {
            is ApprovalRequest -> r.copy(answered = answered)
            is QuestionsRequest -> r.copy(answered = answered, files = QuestionFiles.of(backend, key, r))
        }
    }

    override fun dispatch(action: ComposerAction) {
        when (action) {
            is ComposerAction.SetRun -> setRun(action)
            is ComposerAction.SaveDefaults -> backend.choices.default(env, action.run)
            is ComposerAction.Favorite -> backend.choices.star(action.key, action.on)
            is ComposerAction.Hide -> backend.choices.hide(env, action.key, action.on)
            is ComposerAction.SaveDraft -> saveDraft(action.draft)
            is ComposerAction.Send -> if (!LocalCommands.take(backend, key, action.message, freshOffered(), catalog.driver(flow.value.run.model.instanceId)) { change { isFresh = true } }) send(action.message)
            ComposerAction.KeepHistory -> change { keepsAll = !keepsAll }
            ComposerAction.OpenParent -> synchronized(lock) { thread.subagent?.parentId }?.let { opened(ThreadKey(env, it)) }
            is ComposerAction.RemoveContext -> backend.contexts.remove(key, action.id)
            is ComposerAction.Retry -> if (items.any { it.command.messageId == action.messageId } || !sends.again(action.messageId)) orders.retry(action.messageId)
            is ComposerAction.TakeBack -> flow.value.outgoing.firstOrNull { it.id == action.messageId }.let { orders.takeBack(action.messageId, it?.draft, it?.attachments.orEmpty()) }
            is ComposerAction.Took -> took(action.id)
            is ComposerAction.Discard -> orders.discard(action.messageId, flow.value.outgoing.firstOrNull { it.id == action.messageId }?.state in MAY_BE_THERE)
            is ComposerAction.FindMentions -> mentions.find(action.query, place(), action.pulls)
            is ComposerAction.Attach -> mentions.attach(action, key)
            ComposerAction.FreshSession -> change { isFresh = true }
            ComposerAction.KeepSession -> change { isFresh = false }
            is ComposerAction.PutAttachment -> Unit
            is ComposerAction.RemoveAttachment -> backend.attachments.remove(action.id)
            is ComposerAction.RetryAttachment -> backend.attachments.retry(action.id)
            is ComposerAction.Answer -> answers.answer(action.seen, withModel(action.seen, action.answer))
            is ComposerAction.ForkLatest -> {
                val target = synchronized(lock) { latest.target(data) }
                action.done(target != null)
                if (target != null) latest.fork(target, backend.inbox.row(key)?.title.orEmpty()) { opened(it) }
            }
            is ComposerAction.ReadSkill -> desk.skill(env, place().folder, action.path, action.done)
            is ComposerAction.KeepSecret -> desk.keep(env, id, action.secret, action.done)
            is ComposerAction.ReturnFiles -> action.requests.forEach { QuestionFiles.giveBack(backend, key, it) }
            is ComposerAction.KeepAnswers -> change { backend.keep.answers(key, action.requestId, action.answers) }
            is ComposerAction.EditQueued -> edit(action.messageId)
            is ComposerAction.Redirect -> declineFor(synchronized(lock) { thread.takeIf { it.isLive && isOnline }?.requests }, answers::answer).also { send(action.message) }
        }
    }

    /** An answer that starts a run of its own goes to the provider picked here, if that is another one (T3 `questionAnswerModel`). */
    private fun withModel(seen: PendingRequest, answer: RequestAnswer): RequestAnswer = synchronized(lock) {
        val pick = model?.takeIf { seen is QuestionsRequest && seen.offer.dismissible && it.instanceId != thread.run?.model?.instanceId }
        if (pick != null && answer is RequestAnswer.Answers) answer.copy(model = pick) else answer
    }

    private fun setRun(a: ComposerAction.SetRun) {
        val before = flow.value.run
        backend.choices.recents(env, a.recents)
        change {
            if (a.run.model != before.model) model = a.run.model
            if (a.run.access != before.access) access = a.run.access
        }
        if (a.run.access == before.access) return
        AccessLimits.look(backend, env, a.run, synchronized(lock) { thread.folder }.orEmpty())
        backend.on(env, { change { access = null } }) { machine ->
            accessCommand = submitted { machine.submit(Payloads.access(id, a.run.access)) }
            if (accessCommand == null) change { access = null }
        }
    }

    private fun submitted(submit: () -> String): String? = try {
        submit()
    } catch (_: Exception) {
        backend.notice("That could not be saved")
        null
    }

    /** The queued message that is edited. */
    private fun edit(messageId: String?) {
        // What an edit that was given up had, and what an older one of this message left.
        for (id in setOfNotNull(synchronized(lock) { editing }, messageId)) backend.attachments.clear(QueuedEdit.key(key, id))
        if (messageId != null) backend.attachments.target(QueuedEdit.key(key, messageId), env)
        change { editing = messageId }
    }

    /** A question that has its answer needs what was put in no more. */
    private fun dropAnswered(data: dev.terncode.sync.thread.ThreadData) {
        val kept = backend.keep[key].answers
        if (kept.isEmpty()) return
        for (r in data.records.requests) if (r.id in kept && r.status != RequestStatus.Pending && r.status != RequestStatus.Unknown && r.answers != null) backend.keep.answers(key, r.id, emptyMap())
    }

    private fun saveDraft(next: Draft) {
        if (next == draft) return
        change { draft = next }
        backend.drafts.save(draftKey, next)
    }

    /** The bubble is in the state when this returns. */
    private fun send(message: OutgoingMessage) {
        if (!isSideChat && message.mode == SendMode.Start) sideQuestion(message.text)?.let { return startSide(message, it) }
        // Only a plain send compacts first, as the offer said; steering or queueing goes as it is.
        val offer = flow.value.thread.compact
        val compact = offer != null && !offer.keepsAll && !isFresh && message.mode == SendMode.Start &&
            compactTokens(flow.value.run.model.instanceId) != null
        val (named, context) = backend.contexts.takeFor(key, message)
        val with = with().let { SendWith(it.model, it.fresh, compactFirst = compact, context = context) }
        change { keepsAll = false }
        val files = backend.attachments.take(draftKey, message.id, message.attachments, env, waits = true)
        change { isFresh = false }
        Evidence.note("send_tap") { mapOf("message" to hashOf(message.id)) }
        sends.send(named.copy(attachments = files), with)
    }

    /** Where an `@` or `#` word looks: the thread's folder, or its project's. */
    private fun place(): MentionPlace {
        val project = backend.inbox.row(key)?.project?.id.orEmpty()
        return MentionPlace(env, synchronized(lock) { thread.folder } ?: backend.projectPath(env, project).takeIf { project.isNotEmpty() }.orEmpty(), id, project)
    }

    private fun with() = SendWith(flow.value.run.model.takeIf { thread.run != null || model != null }, isFresh)

    /** The field has them, and its draft is being written: then they are dropped here. */
    private fun took(messageId: String) {
        if (backend.words[messageId]?.isDoubtful == true) backend.notice("Taken back, but it may have been delivered: check before you send it again")
        backend.drafts.whenWritten(draftKey) { backend.words.drop(messageId) }
    }

    private fun forget(machine: Machine) {
        val now = SentCommands.read(machine.commands(id))
        sends.settled(now.mapNotNullTo(HashSet()) { it.command.messageId })
        change { items = now }
    }

    private companion object {
        val SIDE = Regex("^/(?:side|btw(?:[^\\S\\n]+/btw)*)(?=\\s|$)", RegexOption.IGNORE_CASE)

        /** Ten milliseconds on the isolated server, three times measured; a network may part them more. */
        const val WORDS_COME = 400L

        /** As long as the core itself goes on with repeats and pages of a look-up. */
        const val LONG = 45_000L

        /** Where the user is told that it may have been delivered. */
        val MAY_BE_THERE = setOf(SendState.Unfindable, SendState.Unreadable)
        val ENDED = setOf(OutboxStatus.Rejected, OutboxStatus.NotSent, OutboxStatus.NotDelivered)
    }
}
