package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.double
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.words
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.HitRank
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxEnvironment
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.MachineLink
import dev.terncode.feature.inbox.model.MessageHit
import dev.terncode.feature.inbox.model.RowPull
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.Scope
import dev.terncode.feature.inbox.model.Strain
import dev.terncode.feature.inbox.model.ThreadGroups
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UsageChip
import dev.terncode.feature.inbox.model.buildSections
import dev.terncode.feature.inbox.sync.CaptainFleet
import dev.terncode.feature.inbox.sync.CaptainMachine
import dev.terncode.feature.inbox.sync.CaptainWatch
import dev.terncode.feature.inbox.sync.EnvironmentRows
import dev.terncode.feature.inbox.sync.PullRef
import dev.terncode.feature.inbox.sync.RequestText
import dev.terncode.feature.inbox.sync.RowEdit
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.feature.inbox.sync.TagFilter
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.ShellThread
import dev.terncode.sync.OlderCursor
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.shell.ShellStatus
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A machine as the inbox has it. Of the lane. */
private class Env(var known: KnownMachine, val rows: EnvironmentRows) {
    var machine: Machine? = null
    val isOn: Boolean get() = machine?.record?.isEnabled != false

    /** Its threads are in the list. T3 lists none of a machine that is off. */
    val isListed: Boolean get() = known.shown && isOn
    var texts: RequestTexts? = null
    var status = SessionStatus(SessionState.Idle)
    var isLoadingOlder = false

    /** 0 when all of its settled threads are here. */
    val settledFrom: Long get() = rows.frontier?.let { ShellRows.millis(it.settledAt) } ?: 0
    var isBehind = false
    var shell: ShellState? = null

    /** The command that stands behind an edited row. */
    val edits = HashMap<String, String>()
    var wanted: List<EnvironmentRows.Wanted> = emptyList()
    var readAhead: ReadAhead? = null
    var ahead: List<ReadAhead.Next>? = null
    val answers = RowAnswers()

    /** It answers, and what it lists is all of what it would list now. */
    val isLive: Boolean get() = status.state == SessionState.Ready && !isBehind && !rows.isFirst

    fun showAnswers() = rows.answers(answers.shown { rows.thread(it)?.pendingRuntimeRequest?.id })
}

/**
 * The inbox over all machines: what the cache had first, then what they say. The rows of every machine are kept on one
 * thread, the lane; what the screen reads is one immutable state, made anew at most once for everything that waits.
 */
internal class LiveInbox(
    private val lane: ScheduledExecutorService,
    private val on: (environmentId: String, missing: () -> Unit, work: (Machine) -> Unit) -> Unit,
    private val changedMachines: (List<KnownMachine>) -> Unit,
    private val switch: (environmentId: String, on: Boolean) -> Unit,
    private val notice: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val folds: WholeFile? = null,
    private val grouped: WholeFile? = null,
) : InboxSource {
    /** Machines that had Thread groups on when they last said so: the list keeps its groups while they are not there. Of the lane. */
    private var hadGroups: Set<String> = emptySet()

    /** Of the lane. */
    private var workingOpen = true
    private val envs = LinkedHashMap<String, Env>()
    private val flow = MutableStateFlow(InboxState())
    private val isDirty = AtomicBoolean()

    @Volatile
    private var usage: List<UsageChip> = emptyList()

    @Volatile
    private var strains: List<Strain> = emptyList()

    @Volatile
    private var scopes: List<Scope> = Scope.entries

    private val kinds = ConcurrentHashMap<String, MachineKind>()

    /** What kind of machine it says it is, from its config. Any thread. */
    fun kind(environmentId: String, kind: MachineKind) {
        if (kinds.put(environmentId, kind) != kind) dirty()
    }

    /** What the command bar switches between. Any thread. */
    fun scopes(all: List<Scope>) {
        if (scopes == all) return
        scopes = all
        dirty()
    }

    /** How the machines and the accounts are. Any thread. */
    fun vitals(meters: List<UsageChip>, strained: List<Strain>) {
        if (usage == meters && strains == strained) return
        usage = meters
        strains = strained
        dirty()
    }
    /** Threads that are read before they are opened ([ReadAhead]): whether that may be, and where their latest goes. Set before [attach]. */
    @Volatile
    var mayReadAhead: () -> Boolean = { false }
    @Volatile
    var cameAhead: (ThreadKey, dev.terncode.sync.thread.ThreadState) -> Unit = { _, _ -> }

    /** Somebody looks at the app again. Any thread. */
    fun cameBack() = onLane {
        envs.values.forEach { it.ahead = null }
        dirty()
    }

    /** The Unsent section (UnsentDesk): what it lists, and who discards one. Any thread. */
    @Volatile
    var unsentDiscard: (String) -> Unit = {}
    @Volatile
    private var unsent: List<dev.terncode.feature.inbox.model.UnsentTask> = emptyList()
    fun unsent(tasks: List<dev.terncode.feature.inbox.model.UnsentTask>) = if (unsent == tasks) Unit else { unsent = tasks; dirty() }
    private val observers = CopyOnWriteArrayList<() -> Unit>()
    private var wake: ScheduledFuture<*>? = null
    private var wakeAt: Long? = null
    private var syncWake: ScheduledFuture<*>? = null

    /** Machines whose rows may be out of date while they check in (T3 #51161). Of the lane. */
    private val checks = SyncingRows(now)

    /** The machines cannot be reached at all: the user file does not open. */
    private var broken = ""
    override val state: StateFlow<InboxState> get() = flow

    /** Told on the lane after the state is another one. */
    fun observe(changed: () -> Unit): AutoCloseable {
        observers += changed
        return AutoCloseable { observers -= changed }
    }

    /** The first frame's. Before anything else, on the thread that makes the app. */
    fun first(machines: List<KnownMachine>, rows: List<InboxRow>) {
        lane.submit {
            workingOpen = folds?.read { it.readBoolean() } ?: true
            hadGroups = grouped?.read { data -> List(data.readInt()) { data.text() }.toSet() }.orEmpty()
            val by = rows.groupBy { it.key.environmentId }
            for (m in machines) env(m).rows.start(by[m.id].orEmpty())
            build()
        }.get()
    }

    private fun env(m: KnownMachine): Env = envs.getOrPut(m.id) { Env(m, ProviderBadges { envs[m.id]?.machine?.catalog }.let { b -> EnvironmentRows(m.id, { envs[m.id]?.machine?.catalog?.driver(it) }, now, b::badge) }) }.also { it.known = m }

    /** A machine came up. Its watcher feeds the rows from now on. */
    fun attach(machine: Machine, known: KnownMachine) {
        val watcher = Feed(known.id)
        machine.watch(watcher)
        machine.post {
            val texts = RequestTexts(machine.hub, machine.sync) { thread, text -> onLane { text(known.id, thread, text) } }
            watcher.texts = texts
            val ahead = ReadAhead(machine.hub, machine.sync, mayReadAhead) { thread, state -> cameAhead(ThreadKey(known.id, thread), state) }
            watcher.ahead = ahead
            val troubles = troublesOf(machine)
            val queued = queuedOf(machine)
            val answers = RowAnswers.of(machine)
            onLane {
                val env = env(known)
                env.machine = machine
                env.texts = texts
                env.readAhead = ahead
                env.rows.troubles(troubles)
                env.rows.queued(queued)
                env.answers.stored(answers)
                env.showAnswers()
                dirty()
            }
        }
    }

    /** Nothing can connect; what the cache has stays to be read. */
    fun broken(words: String) = onLane {
        broken = words
        dirty()
    }

    /** Those of the first frame that were taken off the phone. One that has come up is not among them. */
    fun gone(ids: Set<String>) = onLane {
        if (envs.values.removeAll { it.known.id in ids && it.machine == null }) dirty()
    }

    /** Taken off the phone. */
    fun gone(id: String) = onLane {
        envs.remove(id)
        dirty()
    }

    /** Machines the user pinned to the top (T3 #49354). Of the lane. */
    private var pins: Set<String> = emptySet()

    fun pinned(ids: Set<String>) = onLane {
        pins = ids
        dirty()
    }

    /** A machine has other ways, or was switched on or off. */
    fun renewed() = dirty()

    /** A machine that is paired again can have another name. */
    fun renamed(id: String, name: String) = onLane {
        envs[id]?.let { it.known = it.known.copy(name = name) }
        dirty()
    }

    private inner class Feed(private val id: String) : MachineWatcher {
        var texts: RequestTexts? = null
        var ahead: ReadAhead? = null

        override fun status(machine: Machine) {
            val status = machine.status
            texts?.online(status.state == SessionState.Ready)
            ahead?.online(status.state == SessionState.Ready)
            val answers = RowAnswers.of(machine)
            onLane {
                envs[id]?.let {
                    it.status = status
                    it.answers.stored(answers)
                    it.showAnswers()
                }
                dirty()
            }
        }

        override fun catalog(machine: Machine) = onLane { envs[id]?.rows?.marksChanged(); dirty() }

        override fun shell(machine: Machine, state: ShellState, change: ShellChange) = onLane { shell(id, state, change) }

        override fun command(machine: Machine, threadId: String, commandId: String) {
            val status = machine.commandStatus(commandId)
            val troubles = troublesOf(machine)
            val queued = queuedOf(machine)
            val answers = RowAnswers.of(machine)
            onLane {
                envs[id]?.answers?.stored(answers)
                envs[id]?.rows?.queued(queued)
                command(id, threadId, commandId, status, troubles)
            }
        }

    }

    private fun onLane(work: () -> Unit) = lane.execute(work)

    private fun shell(id: String, state: ShellState, change: ShellChange) {
        val env = envs[id] ?: return
        env.rows.shell(state, change)
        env.isBehind = state.status == ShellStatus.Synchronizing
        env.shell = state
        env.showAnswers()
        dirty()
    }

    private fun text(id: String, threadId: String, text: RequestText) {
        envs[id]?.rows?.text(threadId, text)
        dirty()
    }

    private fun command(id: String, threadId: String, commandId: String, status: OutboxStatus?, troubles: Map<String, String>) {
        val env = envs[id] ?: return
        env.rows.troubles(troubles)
        env.showAnswers()
        if (env.edits[threadId] == commandId && (status == null || status == OutboxStatus.Rejected || status == OutboxStatus.NotSent)) {
            // The row's own change comes on another stream, at about the same time.
            lane.schedule({ if (env.edits.remove(threadId, commandId)) { env.rows.edit(threadId, null); dirty() } }, if (status == null) SETTLES else 0L, TimeUnit.MILLISECONDS)
        }
        dirty()
    }

    private var lastSettled = -1

    private fun dirty() {
        if (isDirty.compareAndSet(false, true)) lane.execute {
            isDirty.set(false)
            build()
        }
    }

    private fun build() {
        links()
        updateSnoozes()
        val hidden = envs.values.filter { !it.isListed }.mapTo(HashSet()) { it.known.id }
        val before = flow.value
        val environments = envs.values.map(::environment).let { if (it == before.environments) before.environments else it }
        // A moved thread and the copy it left are one conversation: it stands where it goes on, if that is listed.
        val left = envs.values.flatMapTo(HashSet()) { e -> if (e.isListed) e.rows.cameFrom.values else emptyList() }
        // Moved twice, with the machine between them unknown here or off: the last one names the copy the first one points to (T3 cc9ce1bad).
        val passed = left.toHashSet()
        envs.values.flatMapTo(left) { e -> e.rows.moved.filterValues { to -> to in passed || envs[to.environmentId]?.let { if (it.rows.thread(to.threadId) != null) it.isListed else isGone(it, to.threadId) } == true }.keys.map { ThreadKey(e.known.id, it) } }
        // As T3 lists them: a task delegated from a thread that is listed stands under it (threadShell.ts delegatedUnderParent).
        envs.values.flatMapTo(left) { e -> e.rows.delegated.filterValues { from -> envs[from.environmentId]?.takeIf { it.isListed }?.rows?.isListedParent(from.threadId) == true }.keys.map { ThreadKey(e.known.id, it) } }
        // Threads the user hid by their tags on another client stay hidden here (T3 threadTagFilter.ts).
        val byTag = InboxLinks.hiddenByTags(envs.values.map { Triple(it.known.id, it.rows, it.machine?.catalog) })
        left += byTag
        checks.update(envs.mapValues { (_, e) -> RowsCheck(e.status, e.shell?.status, e.shell?.error, e.rows.isFirst) })
        val stale = checks.stale
        val out = leftOut()
        val rows = envs.values.flatMap { e -> if (e.known.id in stale) e.rows.all.map { it.withSyncing(true) } else e.rows.all }.let { all -> if (left.isEmpty()) all else all.filter { it.key !in left } }
        val groupsOn = groupsOn(before.groupsOn)
        // T3's Thread groups: here, off the main thread, so the list only draws them.
        val sections = ThreadGroups.sections(buildSections(rows, hidden, envs.values.filter { it.isListed }.sumOf { it.rows.older }, settledFrom()), groupsOn)
        val projects = envs.values.filter { it.isListed }.flatMap { it.rows.projects }
        val settled = sections.firstOrNull { it.bucket == dev.terncode.feature.inbox.model.Bucket.Settled }?.total ?: 0
        if (settled != lastSettled) {
            lastSettled = settled
            // Counts only: to compare with what T3's desktop app says.
            Evidence.note("settled") { mapOf("total" to settled, "hiddenUnder" to left.size, "older" to envs.values.filter { it.isListed }.joinToString("/") { "${it.rows.older}" }) }
        }
        flow.value = InboxState(
            environments, usage, if (sections == before.sections) before.sections else sections, if (projects == before.projects) before.projects else projects,
            messageHits = messages.hits?.let { h -> if (byTag.isEmpty()) h else h.copy(threads = h.threads.filter { it.key !in byTag }) }, workingOpen = workingOpen, strains = strains, scopes = scopes,
            loaded = envs.values.any { it.isListed && !it.rows.isFirst }, unsent = unsent,
            // T3 shows it in place of the title while a machine is there; before that its own connecting words stand.
            syncingThreads = envs.values.any { it.isListed && it.known.id in checks.syncing && it.known.id !in out } && envs.values.any { it.isListed && it.status.state == SessionState.Ready && !it.rows.isFirst },
            groupsOn = groupsOn, groups = ThreadGroups.joinable(rows, groupsOn).let { if (it == before.groups) before.groups else it },
        )
        for (o in observers) o()
        wantPulls(sections)
        for (env in envs.values) {
            want(env)
            readAhead(env)
        }
        syncWake?.cancel(false)
        syncWake = checks.wakeAt.takeIf { it > 0 }?.let { lane.schedule(::dirty, (it - now()).coerceAtLeast(1), TimeUnit.MILLISECONDS) }
    }

    private val moved = MovedCopies()

    /** The thread is archived or deleted there: the copy it left would open nothing (T3 #53764). */
    private fun isGone(env: Env, threadId: String): Boolean {
        val machine = env.machine?.takeIf { env.isLive && it.record.isEnabled } ?: return false
        return moved.isGone(env.known.id, env.shell ?: return false, threadId) { done -> askFamily(machine, threadId, done) }
    }

    private fun askFamily(machine: Machine, threadId: String, done: (Boolean?) -> Unit) {
        // A machine that does not know families lists every thread it has.
        if ((machine.catalog.whole["shellThreadFamilies"] as? JsonPrimitive)?.booleanOrNull != true) return done(true)
        val payload = buildJsonObject {
            put("threadId", threadId)
            put("compactShell", true)
            put("compactIds", true)
        }.toString()
        machine.post {
            machine.wires.calls?.call("orchestration.getThreadFamily", payload, SEARCH_MILLIS) { a ->
                onLane {
                    done(MovedCopies.lacks(a, threadId))
                    dirty()
                }
            }
        }
    }

    private val pullFlow = MutableStateFlow<List<WantedPull>>(emptyList())

    /** The pull requests of the first rows that are known by their number alone ([BranchPulls]). */
    val wantedPulls: StateFlow<List<WantedPull>> get() = pullFlow

    private fun wantPulls(sections: List<dev.terncode.feature.inbox.model.InboxSection>) {
        pullFlow.value = sections.asSequence().flatMap { s -> s.rows.asSequence() }.filter { it.marks.pull != null }
            .mapNotNull { r -> envs[r.key.environmentId]?.rows?.unknownPull(r.key.threadId)?.let { WantedPull(r.key.environmentId, it, r.bucket == Bucket.Settled) } }
            .distinctBy { it.environmentId to it.ref }.take(MOST_PULLS).toList()
    }

    /** What became of them. Any thread. */
    fun pulls(id: String, found: Map<PullRef, RowPull>) = onLane {
        envs[id]?.rows?.pulls(found)
        dirty()
    }

    /** Machines whose Thread groups beta is on: T3 `threadGroupsEnabledAtom`, the setting alone, and what it was for one that has not said it yet. The last set while it is the same. */
    private fun groupsOn(last: Set<String>): Set<String> {
        val on = envs.values.filter { e -> (e.machine?.catalog?.setting("threadGroupsEnabled") as? JsonPrimitive)?.booleanOrNull ?: (e.known.id in hadGroups) }.mapTo(HashSet()) { it.known.id }
        if (on != hadGroups) {
            hadGroups = on
            grouped?.write { data ->
                data.writeInt(on.size)
                on.forEach { data.text(it) }
            }
        }
        return if (on == last) last else on
    }

    /** Rows of work in hand say how their machine is reached; a parent says Working while a task of it works elsewhere. */
    private fun links() {
        for (e in envs.values) e.rows.link(InboxLinks.phase(e.status, e.machine != null, broken.isNotEmpty() || !e.isOn))
        val remote = InboxLinks.remoteWork(envs.values.map { (it.status.state == SessionState.Ready) to it.rows })
        for (e in envs.values) e.rows.remoteWork(remote[e.known.id].orEmpty())
        val led = captainWatch.update(envs.values.filter { it.isOn }.map { CaptainMachine(it.known.id, it.status.state == SessionState.Ready, it.rows.shellThreads) })
        captainFlow.value = led
        for (e in envs.values) e.rows.captains(if (led.captains.isEmpty()) emptyMap() else led.captains.filterKeys { it.environmentId == e.known.id }.entries.associate { (key, state) -> key.threadId to state.work })
        captainWake?.cancel(false)
        captainWake = captainWatch.wakeAt.takeIf { it > 0 }?.let { lane.schedule(::dirty, (it - now()).coerceAtLeast(1), TimeUnit.MILLISECONDS) }
    }

    private val captainWatch = CaptainWatch(now)
    private val captainFlow = MutableStateFlow(CaptainFleet())
    private var captainWake: ScheduledFuture<*>? = null

    /** The captains of all machines, and what their threads do and need. */
    val captains: StateFlow<CaptainFleet> get() = captainFlow

    /** The highest place below which a machine that is there may have more. */
    private fun settledFrom() = envs.values.filter { it.isListed && it.status.state == SessionState.Ready }.maxOfOrNull { it.settledFrom } ?: 0

    /** T3 #49772: machines that are often offline and do not answer are not waited for while another one is there. */
    private fun leftOut(): Set<String> = OftenOffline.leftOut(
        envs.values.filter { it.machine?.record?.isEnabled == true }.associate { e -> e.known.id to OftenOffline.Seen(e.status, e.machine?.catalog?.whole?.let(OftenOffline::alwaysOn)) },
    )

    private fun want(env: Env) {
        val machine = env.machine ?: return
        val next = env.rows.wanted(RequestTexts.MOST)
        if (next == env.wanted) return
        env.wanted = next
        machine.post { env.texts?.want(next) }
    }

    private fun readAhead(env: Env) {
        val machine = env.machine ?: return
        val next = env.rows.likeliest(ReadAhead.MOST).map { ReadAhead.Next(it.key.threadId, it.time.activityAt) }
        if (next == env.ahead) return
        env.ahead = next
        machine.post { env.readAhead?.want(next) }
    }

    /** Expire before publishing. Frequent inbox updates must not keep postponing the same alarm. */
    private fun updateSnoozes() {
        val at = envs.values.mapNotNull { e -> e.rows.wake().takeIf { it > 0 } }.minOrNull()
        if (at == wakeAt && wake?.isDone == false) return
        wake?.cancel(false)
        wakeAt = at
        wake = at?.let { lane.schedule(::dirty, (it - now()).coerceIn(1, HOUR), TimeUnit.MILLISECONDS) }
    }

    private fun environment(env: Env): InboxEnvironment {
        val link = when {
            env.status.state == SessionState.Ready -> MachineLink(LinkStatus.Online, env.status.route?.let(::routeName).orEmpty(), behind = env.isBehind || env.rows.isFirst)
            broken.isNotEmpty() -> MachineLink(LinkStatus.Offline, problem = broken)
            env.machine == null || env.status.state in CONNECTING -> MachineLink(LinkStatus.Connecting, problem = env.status.problem?.let { trying(it, env.machine?.isOnlyConnect == true) }.orEmpty())
            // The app ended while it was connecting to it. Trying again is the user's: Reconnect is next to these words.
            env.status.state == SessionState.Paused -> MachineLink(LinkStatus.Offline, problem = "The app closed while connecting")
            else -> MachineLink(LinkStatus.Offline, problem = env.status.problem?.words(env.machine?.isOnlyConnect == true).orEmpty())
        }
        return InboxEnvironment(env.known.id, env.known.name, kinds[env.known.id] ?: MachineKind.Server, env.known.tint, link, env.known.shown, pinned = env.known.id in pins, isOn = env.isOn)
    }

    /** Why the last attempt ended, while the next one waits or runs. */
    private fun trying(problem: SessionProblem, isOnlyConnect: Boolean) = when (problem) {
        SessionProblem.Unreachable -> "Not reachable, trying again"
        SessionProblem.Lost -> "Reconnecting"
        else -> problem.words(isOnlyConnect)
    }

    /** A row by its key, as the screen has it. Any thread. */
    fun row(key: ThreadKey): InboxRow? = flow.value.sections.firstNotNullOfOrNull { s -> s.rows.firstOrNull { it.key == key } }
    fun shell(key: ThreadKey): ShellThread? = envs[key.environmentId]?.rows?.thread(key.threadId)

    fun environment(id: String): InboxEnvironment? = flow.value.environments.firstOrNull { it.id == id }

    // What the user does

    override fun dispatch(action: InboxAction) {
        when (action) {
            is InboxAction.OnThread -> onThread(action)
            is InboxAction.Undo -> undo(action.action)
            is InboxAction.Restore -> restore(action, now(), ::send) { k, c -> on(k.environmentId, {}) { m -> runCatching { m.submit(c) } } }
            is InboxAction.ShowEnvironment -> onLane {
                envs[action.id]?.let { it.known = it.known.copy(shown = action.on) }
                changedMachines(envs.values.map { it.known })
                dirty()
            }
            is InboxAction.SwitchEnvironment -> {
                // Switched on, it is listed too: the switch says both.
                if (action.on) dispatch(InboxAction.ShowEnvironment(action.id, true))
                switch(action.id, action.on)
            }
            is InboxAction.Reconnect -> on(action.id, {}) { it.retryNow() }
            InboxAction.LoadOlderSettled -> onLane(::loadOlder)
            is InboxAction.FoldWorking -> onLane {
                workingOpen = action.open
                folds?.write { it.writeBoolean(action.open) }
            }
            is InboxAction.SearchMessages -> onLane { search(action.query) }
            is InboxAction.DiscardUnsent -> unsentDiscard(action.key)
            is InboxAction.EditGroup -> onLane {
                for (e in envs.values) for ((thread, live) in GroupOrders.members(e.rows.shellThreads, action.was.id)) {
                    val next = action.next?.let { ThreadGroups.edited(live, action.was, it) ?: continue }
                    onThread(InboxAction.SetGroup(ThreadKey(e.known.id, thread), next, live))
                }
            }
            is InboxAction.Visit -> on(action.key.environmentId, {}) { m -> runCatching { m.submit(Payloads.visit(action.key.threadId, iso(action.at), opened = false)) } }
            is InboxAction.RegenerateTitle -> on(action.key.environmentId, {}) { m -> runCatching { m.submit(Payloads.regenerateTitle(action.key.threadId)) } }
        }
    }

    /** An empty [title] has the machine make one up; else the row has the new one at once (T3 #62042). */
    fun rename(key: ThreadKey, title: String) =
        if (title.isEmpty()) send(key, null, Payloads.regenerateTitle(key.threadId)) else send(key, RowEdit.Titled(title), Payloads.rename(key.threadId, title))

    private fun onThread(a: InboxAction.OnThread) {
        val id = a.key.threadId
        when (a) {
            is InboxAction.Allow -> answer(a.key, a.seen, a.tap, Decision.Accept)
            is InboxAction.Deny -> answer(a.key, a.seen, a.tap, Decision.Decline)
            is InboxAction.Settle -> send(a.key, RowEdit.Settled, Payloads.settle(id))
            is InboxAction.MoveToRecent -> send(a.key, RowEdit.Recent, if (row(a.key)?.bucket == Bucket.Snoozed) Payloads.unsnooze(id) else Payloads.unsettle(id))
            is InboxAction.Snooze -> send(a.key, RowEdit.Snoozed(a.until), Payloads.snooze(id, iso(a.until)))
            is InboxAction.Pin -> send(a.key, RowEdit.Pinned(a.on), Payloads.pin(id, a.on))
            is InboxAction.MarkUnread -> send(a.key, RowEdit.Unread(a.on), if (a.on) Payloads.markUnread(id) else Payloads.visit(id, iso(now()), opened = false))
            is InboxAction.SetGroup -> send(a.key, RowEdit.Grouped(a.group), GroupOrders.set(id, a.group, a.seen))
            is InboxAction.Archive -> send(a.key, RowEdit.Gone, Payloads.archive(id, true))
            is InboxAction.Delete -> send(a.key, RowEdit.Gone, Payloads.delete(id))
        }
    }

    private fun iso(millis: Long) = Instant.ofEpochMilli(millis).toString()

    private fun undo(a: InboxAction.OnThread) {
        val id = a.key.threadId
        when (a) {
            is InboxAction.Settle -> send(a.key, RowEdit.Recent, Payloads.unsettle(id))
            is InboxAction.Snooze -> send(a.key, RowEdit.Recent, Payloads.unsnooze(id))
            is InboxAction.MoveToRecent -> send(a.key, RowEdit.Settled, Payloads.settle(id))
            is InboxAction.Archive -> send(a.key, null, Payloads.archive(id, false))
            // T3 asks first and has no undo for it: the row left before the command went.
            is InboxAction.Delete -> Unit
            is InboxAction.Pin -> send(a.key, RowEdit.Pinned(!a.on), Payloads.pin(id, !a.on))
            is InboxAction.SetGroup -> onThread(InboxAction.SetGroup(a.key, a.seen, a.group))
            is InboxAction.MarkUnread -> onThread(a.copy(on = !a.on))
            is InboxAction.Allow, is InboxAction.Deny -> Unit
        }
    }

    /** The row changes at once; it changes back if the machine says no. */
    private fun send(key: ThreadKey, edit: RowEdit?, command: NewCommand) {
        onLane {
            envs[key.environmentId]?.rows?.edit(key.threadId, edit)
            dirty()
        }
        on(key.environmentId, { failed(key) }) { machine ->
            val sent = try {
                machine.submit(command)
            } catch (_: Exception) {
                failed(key)
                return@on
            }
            onLane { if (edit != null) envs[key.environmentId]?.edits?.put(key.threadId, sent) }
        }
    }

    private fun failed(key: ThreadKey) {
        onLane {
            envs[key.environmentId]?.rows?.edit(key.threadId, null)
            dirty()
        }
        notice("That could not be saved")
    }

    /**
     * Only to the request the user saw, as it was on the row: compared with the row as it is now, with the machine's own row,
     * and, before anything is allowed, with the thread itself. The row hears what became of the tap on every path.
     */
    private fun answer(key: ThreadKey, seen: RowRequest, tap: Long, decision: Decision) {
        val heard = { phase: AnswerPhase -> onLane { heard(key, tap, phase) } }
        onLane {
            val env = envs[key.environmentId] ?: return@onLane
            env.answers.tapped(key.threadId, seen.id, decision == Decision.Accept, tap)
            env.showAnswers()
            dirty()
            val now = env.rows.row(key.threadId)?.request
            if (now == null || !now.asksAs(seen)) return@onLane heard(key, tap, AnswerPhase.NotSent)
            on(key.environmentId, { heard(AnswerPhase.NotSent) }) { machine -> answerRow(RowTap(machine, key.threadId, seen, decision), notice, heard) }
        }
    }

    /** The query that was asked last, and what came for it so far. Of the lane. */
    private val messages = MessageSearch()

    /** Every machine that is there is asked; what a fast one found does not wait for a slow one. */
    private fun search(query: String) {
        val asked = envs.values.filter { env -> env.isListed && env.status.state == SessionState.Ready && env.machine != null }
        messages.asked(query, asked.size)
        dirty()
        for (env in asked) {
            val machine = env.machine ?: continue
            val payload = buildJsonObject {
                put("query", query.take(MOST_QUERY))
                put("limit", MOST_FOUND)
                put("environmentLabel", env.known.name)
                env.rows.frontier?.let { put("olderSettledBefore", it.settledAt) }
            }.toString()
            val went = machine.post { machine.wires.calls?.call("orchestration.searchThreads", payload, SEARCH_MILLIS) { answer -> onLane { found(env, query, answer) } } ?: onLane { found(env, query, null) } }
            if (!went) found(env, query, null)
        }
    }

    private fun found(env: Env, query: String, answer: Answer?) {
        val value = (answer as? Answer.Given)?.value ?: return if (messages.came(query, null)) dirty() else Unit
        val hides = env.machine?.catalog?.let { TagFilter.hiddenTags(it.setting("hideTaggedThreads"), it.setting("hiddenThreadTags")) }
        val older = runCatching { DirectDecoder.shellPage(value.toString()) }.getOrDefault(emptyList())
            .filter { t -> hides?.any { it in t.tags } != true }.mapNotNull(env.rows::rowOf).associateBy { it.key.threadId }
        val matches = value.list("matches").associateBy { it.words("threadId") }
        val new = (matches.keys + older.keys).map { id ->
            val match = matches[id]
            MessageHit(ThreadKey(env.known.id, id), match?.words("snippet").orEmpty(), older[id], match?.words("messageId")?.ifEmpty { null }, HitRank(match?.double("quality") ?: 1.0, match?.int("hits") ?: 1, match?.words("source") == "user", match?.words("messageCreatedAt").orEmpty()))
        }
        if (messages.came(query, new)) dirty()
    }

    /** The next page, of the machines whose threads would stand highest: as T3's client reads them. */
    private fun loadOlder() {
        val able = envs.values.filter { it.isListed && it.rows.frontier != null }
        // One that is away holds none of the others back (T3 #55406): it is asked, and said to be away, when no other has more.
        val there = able.filter { it.status.state == SessionState.Ready }.ifEmpty { able }
        val top = there.maxOfOrNull { it.settledFrom } ?: return
        for (env in there) if (env.settledFrom == top && !env.isLoadingOlder) {
            val from = env.rows.frontier ?: continue
            val machine = env.machine?.takeIf { env.status.state == SessionState.Ready }
            env.isLoadingOlder = machine != null && machine.post { machine.olderSettled(from, OLDER_PAGE) { page -> onLane { came(env, from, page) } } }
            if (!env.isLoadingOlder) notice("${env.known.name} is not there")
        }
    }

    private fun came(env: Env, from: OlderCursor, page: List<ShellThread>?) {
        env.isLoadingOlder = false
        if (page == null) notice("The older threads of ${env.known.name} did not come")
        // Another snapshot begins anew.
        else if (env.rows.frontier == from) env.rows.olderPage(page, OLDER_PAGE)
        dirty()
    }

    private fun heard(key: ThreadKey, tap: Long, phase: AnswerPhase) {
        val env = envs[key.environmentId] ?: return
        env.answers.heard(key.threadId, tap, phase)
        env.showAnswers()
        dirty()
    }

    private companion object {
        val CONNECTING = setOf(SessionState.Resolving, SessionState.Authorizing, SessionState.Opening, SessionState.ConfigSync, SessionState.Backoff)
        const val SETTLES = 1_500L

        /** T3's own page. */
        const val OLDER_PAGE = 25
        const val HOUR = 3_600_000L
        const val MOST_PULLS = 40
        const val MOST_QUERY = 200
        const val MOST_FOUND = 30
        const val SEARCH_MILLIS = 15_000L
    }
}
