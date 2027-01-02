package dev.terncode.live

import dev.terncode.account.AccountPorts
import dev.terncode.account.Accounts
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.ConnectHttp
import dev.terncode.connect.ConnectIdentity
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.ProofKey
import dev.terncode.connect.RetryHolds
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.feature.inbox.sync.StoredRow
import dev.terncode.feature.projects.Project
import dev.terncode.feature.settings.MachineStays
import dev.terncode.feature.settings.originOf
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.net.ClientIdentity
import dev.terncode.net.NetEngine
import dev.terncode.net.NetTimes
import dev.terncode.net.RouteKind
import dev.terncode.net.Routes
import dev.terncode.net.TokenShelf
import dev.terncode.protocol.decode.direct.Warmup
import dev.terncode.protocol.model.ShellThread
import dev.terncode.store.CacheStore
import dev.terncode.store.EnvironmentRecord
import dev.terncode.store.InboxColumns
import dev.terncode.store.InboxRules
import dev.terncode.store.LaunchScreen
import dev.terncode.store.MachineRemoval
import dev.terncode.store.SecretVault
import dev.terncode.store.StoreFiles
import dev.terncode.store.StoreProblems
import dev.terncode.store.ThreadTail
import dev.terncode.store.UserStore
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.SyncStore
import java.io.File
import java.security.GeneralSecurityException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKey
import okhttp3.OkHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The phone's keys. [reset] makes new ones: every pairing of the phone ends. */
internal class BackendKeys(val proof: () -> ProofKey, val storage: () -> SecretKey, val reset: () -> Unit = {})

/** What the phone gives. [main] runs a task on the main thread. [problem] hears what went wrong, by its kind only. */
internal class BackendPorts(
    val files: StoreFiles,
    val folder: File,
    val keys: BackendKeys,
    val main: (() -> Unit) -> Unit,
    val isMain: () -> Boolean,
    val problem: (String, Throwable) -> Unit,
    val policy: HostPolicy = HostPolicy.Sandbox,
    val connect: Boolean = false,
    val model: String = "Android",
    val diedByItself: () -> Boolean = { true },
    val prepare: (Picked, File) -> Prepared = ::asIs,
    /** For what can be had again. */
    val cache: File = folder,
)

/**
 * Everything behind the screens, once per process. Comes up in two steps: [load] reads what the first frame shows and
 * touches neither network nor keys; [start], after that frame, opens the user's file, the keys and the connections.
 */
internal class Backend(private val ports: BackendPorts) {
    /** Its tasks' failures are told, which an executor of this kind would keep to itself. */
    private val lane: ScheduledExecutorService = object : ScheduledThreadPoolExecutor(1, { Thread(it, "tern-inbox").apply { isDaemon = true } }) {
        override fun afterExecute(task: Runnable, thrown: Throwable?) {
            if (task is Future<*> && task.isDone && !task.isCancelled) try {
                task.get()
            } catch (e: ExecutionException) {
                ports.problem("a task of the inbox", e.cause ?: e)
            }
        }
    }
    private val engine by lazy { NetEngine(IDENTITY, isMainThread = ports.isMain) }
    private val cache = CacheStore(ports.files, Executor { engine.decode.execute(it) }, InboxRules(::columns), StoreProblems { what, e -> ports.problem(what, e) })
    private val startFile = StartFile(ports.folder)
    private val kept = File(ports.folder, "catalogs")

    private val machines = ConcurrentHashMap<String, Machine>()
    private val projects = ProjectRows { machines[it.id] === it }
    val projectList: StateFlow<List<Project>> get() = projects.all
    val repositories: Map<String, String> get() = projects.repositories

    /** Taken off the phone since the app started, and not paired again: whatever still comes back for one of them is not kept. */
    private val gone = ConcurrentHashMap.newKeySet<String>()

    /** Any thread. */
    fun isGone(environmentId: String): Boolean = environmentId in gone
    private val gate = Any()
    private val bringing = Any()
    private var isStarted = false
    private val waiting = ArrayList<() -> Unit>()

    @Volatile
    private var known: List<KnownMachine> = emptyList()

    /** One per process, however often it is asked for. A file that does not open is tried again the next time. */
    private val userFile = lazy { UserStore(ports.files.openUser()) }
    private val user: UserStore by userFile
    @Volatile
    private var isForeground = true
    @Volatile
    private var offline = false

    /** The user wants to be notified: the connections stay while the app is away ([AwayWatch]). */
    @Volatile
    var stays = false
    private val isAwake: Boolean get() = isForeground || stays || keeping > 0

    /** Files that come to be saved or shared. */
    @Volatile
    private var keeping = 0
    private val transfers = ConcurrentHashMap<String, Int>()
    @Volatile
    private var speaker: String? = null

    fun speaking(id: String?) {
        val old = speaker
        speaker = id
        if (old != id) {
            old?.let(::workChanged)
            id?.let(::workChanged)
        }
    }

    private fun workChanged(id: String) {
        if (!isForeground) machines[id]?.let { m -> m.post { if (!isForeground) updateUse(m) } }
    }

    private fun updateUse(m: Machine) {
        val active = m.id == speaker || transfers.containsKey(m.id) || attachments.needsConnection(m.id) || m.hasPendingSend()
        if (!active && isToRest && !isAwake) m.stop()
        m.backgroundUse(active)
        if (active && m.status.state == SessionState.Idle && m.record.isEnabled) m.start()
    }

    /** The connections stay for [work], also when the user looks at something else meanwhile. Main thread. */
    suspend fun <T> staying(id: String?, work: suspend () -> T): T = withContext(Dispatchers.Main.immediate) {
        keeping++
        if (id != null && transfers.merge(id, 1, Int::plus) == 1) workChanged(id)
        try {
            work()
        } finally {
            keeping--
            if (id != null && transfers.computeIfPresent(id) { _, n -> (n - 1).takeIf { it > 0 } } == null) workChanged(id)
            if (isToRest) rest()
        }
    }

    @Volatile
    private var isToRest = false
    private val front = kotlinx.coroutines.flow.MutableStateFlow(true)

    /** Somebody looks at the app. */
    val inFront: StateFlow<Boolean> get() = front

    @Volatile
    private var isBroken = false
    private var opening: Future<*>? = null

    val prefs = PhonePrefs(ports.folder, lane)
    val rowLayouts = RowLayouts(prefs)
    /** Pinned machines, and those taken off that T3 Connect does not add back. */
    val marks = MachineMarks(WholeFile(File(ports.folder, "marks")))
    /** Which machines may answer for each other's pull requests. */
    internal val pullTrusts = PullTrusts(WholeFile(File(ports.folder, "pull-routing")))
    internal val pullRouting = PullRouting({ machines.keys.map { RoutedCalls(calls(it) as LiveCalls, this) } })
    val drafts = Drafts(File(ports.folder, "drafts"), ::isGone)
    val words = KeptWords(File(ports.folder, "words"), ::isGone)
    val captainDraft = CaptainDraft(WholeFile(File(ports.folder, "captain-draft")))
    internal val unsent = UnsentDesk(File(ports.folder, "unsent"), this)
    val choices = Choices(ports.folder, lane) { machines.mapValues { it.value.catalog } }
    val pictures: PictureDesk = PictureDesk(PicturePorts(File(ports.folder, "pictures"), ::on, fetch = { env, resource, into -> calls(env).fetch(resource, into) }, videos = VideoPorts(File(ports.folder, "videos"), { env, resource -> calls(env).file(resource) }, { env -> calls(env).name }), own = { attachments.fileOf(it) }, again = { env -> calls(env).online.first { it }.also { attachments.quiet(env) } }))
    val icons = ProjectIconDesk(File(ports.folder, "project-icons"), ::calls)
    private val toolIcons = ConcurrentHashMap<String, ToolIconDesk>()
    internal fun toolIcons(environmentId: String): ToolIconDesk = toolIcons.computeIfAbsent(environmentId) { ToolIconDesk(calls(it), pictures.of(it)) }
    internal val keep = ComposerKeep(File(ports.folder, "composer"), ::isGone)
    val contexts = ContextDesk(keep)
    val workspaces = WorkspaceCatalogs(::calls)
    val attachments: AttachDesk = AttachDesk(AttachPorts(File(ports.folder, "attached"), ::onFiles, ::on, ::notice, ports.prepare, launch = { unsent.state(it) }, isGone = ::isGone, later = ::later, refused = ::fileRefused, taken = { env, message, a, file -> pictures.keep(env, AttachmentMark.sentName(message, a.name, a.size), file) }))
    val latest = LatestKept()
    val inbox = LiveInbox(lane, ::on, ::keepMachines, { id, on -> engineIo { quietly { MachineSwitch.switch(this, id, on) } } }, ::notice, folds = WholeFile(File(ports.folder, "folds")), grouped = WholeFile(File(ports.folder, "grouped")))
    /** For files: a provider may be slow, and a picture takes room while it is read. */
    private val filePool = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, LinkedBlockingQueue()) { Thread(it, "tern-files").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }

    private fun later(millis: Long, task: () -> Unit) {
        try {
            lane.schedule({ onFiles(task) }, millis, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            // The app is going.
        }
    }

    /** A file of a message that waits in the outbox cannot go up: the user has the message back, and decides. */
    private fun fileRefused(environmentId: String, messageId: String, name: String): Unit = on(environmentId, {}) { machine ->
        val item = machine.commandsByThread().values.flatten().firstOrNull { it.command.messageId == messageId } ?: return@on
        val sends = sends(ThreadKey(environmentId, item.command.threadId))
        val words = sends.typed(messageId)?.draft ?: Draft(SentCommands.head(item)?.text.orEmpty())
        notice("$name could not be sent. The message is back in the field")
        MessageOrders(this, sends) { }.takeBack(messageId, words, attachments.of(messageId))
    }

    private fun onFiles(task: () -> Unit): Boolean = try {
        filePool.execute {
            try {
                task()
            } catch (e: Exception) {
                ports.problem("files", e)
            }
        }
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    val files = FileDesk(File(ports.cache, "files"), ::calls)

    val desk = PairingDesk(
        DeskPorts({ engine }, ports.policy, { user }, ::shelf, BackendKeys(ports.keys.proof, ports.keys.storage, ::resetKeys), ::engineIo, { marks.added(it.id); paired(it) }, ports.problem),
    )
    val policy: HostPolicy get() = ports.policy

    /** Only where real machines may be reached at all. */
    val connects: Boolean get() = ports.connect && ports.policy == HostPolicy.Real
    private val connect by lazy { T3Connect(ConnectPorts(::accounts, { user }, ::paired, marks, ::whileOpen)) }
    val account by lazy { AccountDesk(connect, ::engineIo, ports.problem) }

    private fun whileOpen(millis: Long, work: () -> Unit) {
        try {
            lane.schedule({ if (isAwake) engineIo { quietly(work) } }, millis, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            // It is being closed.
        }
    }

    private fun quietly(work: () -> Unit) = try {
        work()
    } catch (e: Exception) {
        ports.problem("keep a connection", e)
    }

    @Volatile
    private var connectHttp: ConnectHttp? = null

    private fun accounts(): Accounts {
        check(connects) { "not in this build" }
        val holds = Holds(WholeFile(File(ports.folder, "holds")))
        val identity = ConnectIdentity(USER_AGENT, "$LABEL · ${ports.model}")
        val http = ConnectHttp(identity, dev.terncode.connect.HostPolicy(loopbackAllowed = false), engine.clock, RetryHolds(until = holds.map, onChange = holds::write), onTiming = { step, status, ms -> NetTimes.note { "connect $step $status $ms" } }, base = engine.sharing(), cleartext = false)
        connectHttp = http
        val vault = StoredAccounts(user, SecretVault(user, ports.keys.storage))
        return Accounts(AccountPorts(ConnectConfig.packaged(), http, DpopProofs(ports.keys.proof(), engine.clock), vault, deviceId(), System::currentTimeMillis, ::newId))
    }

    private fun newId() = UUID.randomUUID().toString()

    /** Random, of this install. */
    private fun deviceId(): String {
        val file = WholeFile(File(ports.folder, "device"))
        return file.read { it.text() }?.takeIf { it.length in 8..64 } ?: newId().also { id -> check(file.write { it.text(id) }) { "the device id" } }
    }

    /** What the user is to be told, until a window has shown it. */
    val notices = Notices()

    fun notice(words: String) = notices.say(words)

    // The first frame

    /** Off the main thread, before the first frame. Reads two small files and one query of the cache. */
    fun load() {
        known = startFile.read()
        prefs.load()
        val now = System.currentTimeMillis()
        val rows = launchRows(now)
        drafts.load()
        inbox.first(known, rows)
    }

    private fun launchRows(now: Long): List<InboxRow> {
        if (known.isEmpty()) return emptyList()
        val launch = cache.launch(0).get()
        return launch.inbox.mapNotNull { StoredRow.decode(it.environmentId, it.threadId, it.title, it.place.bucket, it.place.unread, it.place.line, now) }
    }

    /** Of the store's writer: where a row stands and what the first frame shows of it. */
    private fun columns(environmentId: String, t: ShellThread, now: Long): InboxColumns {
        val project = projects.row(environmentId, t.projectId) ?: RowProject(environmentId, t.projectId, "", "?", 0)
        val row = ShellRows.row(environmentId, t, project, now, driver = catalog(environmentId)::driver) ?: return InboxColumns(StoredRow.UNLISTED, 0)
        return InboxColumns(row.bucket.ordinal.toLong(), row.place.sortKey, row.place.unread, StoredRow.encode(row))
    }

    // After it

    /** Off the main thread, once, when the inbox has been drawn. */
    fun start() {
        choices.load()
        words.load()
        attachments.load()
        attachments.observe { if (!isForeground) machines.keys.forEach(::workChanged) }
        unsent.start()
        // The decoders' first use costs more than any later one: before the first real value, and not in its way.
        engine.decode.execute {
            val from = System.nanoTime()
            runCatching { Warmup.run() }.onFailure { ports.problem("warm the decoders", it) }
            Evidence.note("decoder_warm") { mapOf("ms" to (System.nanoTime() - from) / 1_000_000) }
        }
        marks.pinsChanged = inbox::pinned
        marks.load()
        inbox.pinned(marks.pins.value)
        if (!openUser()) {
            inbox.broken("The app's data cannot be opened")
            openAgain(FIRST_WAIT)
        }
        opened()
        // T3 lists the account's machines once it starts, and puts new ones on the phone.
        if (connects && !isBroken) engineIo { quietly { if (user.secretKeys(StoredAccounts.PREFIX).isNotEmpty()) connect.listAll() else if (user.environments().isEmpty()) nobody() } }
    }

    /** A file that did not open may the next time: nothing stays broken until the process ends. */
    private fun openUser(): Boolean = try {
        open().forEach(::bring)
        isBroken = false
        true
    } catch (e: Exception) {
        isBroken = true
        ports.problem("open the user file", e)
        false
    }

    /** One after the other: whoever asks for it sooner takes the place of the one that waits. */
    private fun openAgain(wait: Long) {
        synchronized(gate) {
            opening?.cancel(false)
            opening = try {
                lane.schedule({ engineIo { tryAgain(wait) } }, wait, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) {
                // It is being closed.
                null
            }
        }
    }

    private fun tryAgain(wait: Long) {
        if (!isBroken) return
        if (openUser()) inbox.broken("") else openAgain(minOf(maxOf(wait, FIRST_WAIT) * 2, LAST_WAIT))
    }

    private fun open(): List<EnvironmentRecord> {
        val (wayless, rest) = user.environments().partition { it.routesJson == WAYLESS }
        wayless.forEach(::forget)
        // What has messages still is shown, so that the user can do something about them.
        val records = rest.filter { it.isEnabled || MachineSwitch.isOff(it) } + user.environments().filter { it.routesJson == WAYLESS }.map { it.copy(isEnabled = true) }
        val shown = known.associateBy { it.id }
        inbox.gone(shown.keys - records.mapTo(HashSet()) { it.id })
        keepMachines(records.map { KnownMachine(it.id, it.label, it.tint.toInt(), shown[it.id]?.shown ?: true) })
        return records
    }

    /** A machine that a sign-out left without a way: what was loaded of it goes. One with messages that were not delivered stays. */
    private fun forget(record: EnvironmentRecord) {
        val removal = MachineRemoval(user, cache)
        // A launch that cannot be read may be its: then it stays too, and the user can take it off.
        if (removal.undelivered(record.id) == 0 && unsent.settle() && unsent.isAllRead && unsent.count(record.id) == 0) removal.remove(record.id, listOf(TOKEN + record.id)).also {
            pictures.forget(record.id)
            icons.forget(record.id)
            attachments.forget(record.id)
        }
    }

    /** As soon as the files are read. Any thread. */
    fun whenStarted(work: () -> Unit) {
        synchronized(gate) {
            if (!isStarted) {
                waiting += work
                return
            }
        }
        work()
    }

    private fun opened() {
        val late = synchronized(gate) {
            isStarted = true
            waiting.toList().also { waiting.clear() }
        }
        late.forEach { it() }
    }

    private fun keepMachines(all: List<KnownMachine>) {
        known = all
        lane.execute { startFile.write(all) }
    }

    private fun shelf(store: UserStore): TokenShelf {
        val vault = SecretVault(store, ports.keys.storage)
        return object : TokenShelf {
            override fun read(environmentId: String) = unchecked { vault.get(TOKEN + environmentId) }
            override fun write(environmentId: String, token: String) = unchecked { vault.put(TOKEN + environmentId, token) }
            override fun delete(environmentId: String) = unchecked { vault.delete(TOKEN + environmentId) }
        }
    }

    /** :data:net takes an unchecked failure for "not this time"; another kind would end the process. */
    private inline fun <T> unchecked(work: () -> T): T = try {
        work()
    } catch (e: GeneralSecurityException) {
        throw IllegalStateException(e.javaClass.simpleName)
    }

    private fun parts(store: UserStore) = MachineParts(engine, cache, MachineUser(store, ports.diedByItself), shelf(store), ports.keys.proof(), lane, ports.policy::allows, ports.problem, if (connects) connect else null) { if (connects) connect.insist(it) }

    private fun bring(record: EnvironmentRecord) = synchronized(bringing) {
        if (!machines.containsKey(record.id)) bring(Machine.real(record, parts(user)))
    }

    fun store(environmentId: String, sync: Executor): SyncStore = cache.environment(environmentId, sync)

    /** Also for the tests, with a machine of their own. */
    fun bring(machine: Machine) {
        gone -= machine.id
        machines[machine.id] = machine
        machine.ready = { attachments.ready(machine.id, it.messageId, it.payload) }
        val here = known.firstOrNull { it.id == machine.id } ?: KnownMachine(machine.id, machine.name, machine.record.tint.toInt()).also { keepMachines(known + it) }
        machine.post {
            machine.make()
            resolveWords(machine)
            attachments.resolve(machine)
        }
        calls[machine.id]?.let { c -> machine.post { c.attach(machine) } }
        // Before anybody else, so that the store's rules know a project when its rows are saved.
        machine.watch(Keeper(WholeFile(File(kept, hashOf(machine.id)))).also { it.read(machine) })
        machine.watch(Cleaner(::notice) { m, thread, item -> QueuedEdit.refused(this, m, thread, item) })
        machine.watch(attachments)
        val stars = StarWriter(choices) { lane.execute(it) }
        machine.watch(stars)
        choices.observe { machine.post { stars.tell(machine) } }
        inbox.attach(machine, here)
        machine.post {
            if (offline) machine.networkLost()
            if (!isForeground) {
                machine.background()
                updateUse(machine)
            }
            if (isAwake) machine.start()
        }
    }

    /** Words that were being taken back when the process before this one ended: the outbox, as it was read, says whether it let go of them. Nothing has been sent yet. */
    private fun resolveWords(machine: Machine) {
        for (word in words.leftOf(machine.id)) {
            // The queue is the machine's: its thread will say.
            if (word.from == WordsFrom.Queue) continue
            val isThere = machine.commands(word.thread.threadId).any { it.command.messageId == word.messageId }
            if (isThere) words.drop(word.messageId) else words.ready(word.messageId)
        }
    }

    /** Keeps what the cache's rows and the next start need of a machine. */
    private inner class Keeper(private val file: WholeFile) : MachineWatcher {
        override fun command(machine: Machine, threadId: String, commandId: String) = workChanged(machine.id)

        fun read(machine: Machine) = file.read { it.text() }?.let { machine.configured(it, isKept = true) }

        override fun status(machine: Machine) {
            Evidence.note("session") { mapOf("machine" to hashOf(machine.id), "state" to machine.status.state, "problem" to (machine.status.problem ?: "none")) }
            if (!offline && connects && isAwake && (machine.status.problem == SessionProblem.Unreachable || machine.status.problem == SessionProblem.OtherMachine) && machine.hasConnect) engineIo { quietly { connect.lookAgain() } }
        }

        override fun catalog(machine: Machine) {
            val catalog = machine.catalog
            // T3 `resolveEnvironmentMachineKind`: the icon chosen on the machine, else what it is.
            catalog.whole.let { inbox.kind(machine.id, MachineKind.of(it.at("settings").text("environmentIcon") ?: it.at("environment", "platform").text("machine"))) }
            if (machine.isOnline) rowLayouts.told(catalog.whole)
            if (machine.isOnline) lane.execute { file.write { it.text(catalog.encode()) } }
            // T3 followServerLabel: the machine names itself, and a rename there shows here without a reconnect. Not what was kept.
            if (machine.isOnline || machine.status.state == SessionState.ConfigSync) MachineNames.reported(catalog.whole)?.takeIf { it != machine.name }?.let { name ->
                engineIo { changeMachine(machine.id) { MachineNames.renamed(it, name) } }
            }
        }

        override fun shell(machine: Machine, state: ShellState, change: ShellChange) {
            if (change.everything) Evidence.note("shell") { mapOf("machine" to hashOf(machine.id), "status" to state.status, "threads" to (state.data?.threads?.size ?: -1)) }
            if (!change.everything && change.projects.isEmpty()) return
            projects.replace(machine, state.data?.projects.orEmpty())
        }
    }

    fun machine(environmentId: String): Machine? = machines[environmentId]

    /** One of several ways to a machine. */
    fun removeRoute(environmentId: String, routeId: String) {
        engineIo {
            user.changeEnvironment(environmentId) { known, _ ->
                val left = known?.let { Routes.decode(it.routesJson) }.orEmpty().filter { it.route.id != routeId }
                if (known == null || left.isEmpty()) null else known.copy(routesJson = Routes.encode(left), updatedAt = System.currentTimeMillis())
            }?.let(::paired)
        }
    }

    /** Takes a machine off the phone with everything that is kept of it. Null when it is gone. */
    suspend fun removeMachine(environmentId: String, anyway: Boolean): MachineStays? = withContext(Dispatchers.IO) {
        val store = user
        val record = store.environments().firstOrNull { it.id == environmentId } ?: return@withContext null
        val removal = MachineRemoval(store, cache)
        if (!unsent.settle()) return@withContext notRemoved(record)
        val waiting = removal.undelivered(environmentId) + unsent.count(environmentId)
        if (waiting > 0 && !anyway) return@withContext MachineStays.WouldLose(if (waiting == 1) "Something you did has not reached ${record.label} yet." else "$waiting things you did have not reached ${record.label} yet.")
        if (!unsent.bury(environmentId)) return@withContext notRemoved(record)
        machines.remove(environmentId)?.let { m ->
            val ended = CountDownLatch(1)
            if (!m.post { try { m.stop() } finally { ended.countDown() } }) ended.countDown()
            ended.await(5, TimeUnit.SECONDS)
            m.sync.shutdown()
        }
        gone += environmentId
        calls.remove(environmentId)
        toolIcons.remove(environmentId)
        removal.remove(environmentId, listOf(TOKEN + environmentId))
        marks.remove(environmentId)
        pullTrusts.forget(environmentId)
        pictures.forget(environmentId)
        icons.forget(environmentId)
        attachments.forget(environmentId)
        files.forget(environmentId)
        drafts.forget("$environmentId/")
        keep.forget(environmentId)
        contexts.forget(environmentId)
        words.forget(environmentId)
        unsent.forget(environmentId)
        for (key in sends.keys.filter { it.environmentId == environmentId }) sends.remove(key)?.forget()
        workspaces.forget(environmentId)
        projects.forget(environmentId)
        removed(environmentId)
        // After what its connection still asked to be written there.
        lane.execute { File(kept, hashOf(environmentId)).delete() }
        keepMachines(known.filter { it.id != environmentId })
        inbox.gone(environmentId)
        null
    }

    /** Something that waits could be its, and would go out if it were paired again. */
    private fun notRemoved(record: EnvironmentRecord): MachineStays {
        notice("${record.label} was not taken off: the phone cannot check for unsent tasks right now. Close the app, open it again and try once more")
        return MachineStays.NotNow
    }

    /** Who else keeps something of a machine that goes. */
    var removed: (String) -> Unit = {}

    /** The phone has no way to a machine any more: its account was signed out. Not on the main thread. */
    @Volatile
    var signedOut: (String) -> Unit = {}

    /** The machine is the phone's, and the phone may still go to it. Also while that is not known yet. */
    fun holds(environmentId: String): Boolean = isBroken || !synchronized(gate) { isStarted } || machines[environmentId]?.let { Routes.decode(it.record.routesJson).isNotEmpty() } == true

    /** The app has started with no machine and no account. Not on the main thread. */
    @Volatile
    var nobody: () -> Unit = {}

    /** A launch went on under another thread id (T3 #49292): what shows the first shows the second. Any thread. */
    var relaunched: (from: ThreadKey, to: ThreadKey) -> Unit = { _, _ -> }

    /** Bytes of what can be loaded again. */
    fun cacheSize(): Long = ports.files.cacheBytes()

    /** On the machine's sync thread, as soon as there is one; [missing] when there is no such machine. Any thread. */
    fun on(environmentId: String, missing: () -> Unit, work: (Machine) -> Unit) {
        synchronized(gate) {
            if (machines[environmentId] == null && !isStarted) {
                waiting += { on(environmentId, missing, work) }
                return
            }
        }
        val machine = machines[environmentId]
        if (machine == null || !machine.post { work(machine) }) missing()
    }

    // Pairing

    private fun engineIo(task: () -> Unit): Boolean = try {
        lane.execute { engine.io(task) }
        true
    } catch (_: RuntimeException) {
        false
    }

    /** T3's pin of an environment: on this phone only, written off the main thread. */
    fun pinMachine(environmentId: String, on: Boolean) = lane.execute { marks.pin(environmentId, on) }

    internal fun changeMachine(id: String, change: (EnvironmentRecord) -> EnvironmentRecord?) = user.changeEnvironment(id) { known, _ -> known?.let(change) }?.let(::paired)

    /** A new pairing, stored: of a machine that runs already it is told to that one. */
    internal fun paired(record: EnvironmentRecord) {
        if (Routes.decode(record.routesJson).isEmpty()) signedOut(record.id)
        val there = synchronized(bringing) { machines[record.id].also { if (it == null && record.isEnabled) bring(record) } } ?: return
        keepMachines(known.map { if (it.id == record.id) it.copy(name = record.label) else it })
        inbox.renamed(record.id, record.label)
        // As it is stored by then: of two changes the later one counts, whichever is told first.
        there.post {
            there.renew(user.environments().firstOrNull { it.id == record.id } ?: record, isAwake)
            inbox.renewed()
        }
    }

    private fun resetKeys() {
        ports.keys.reset()
        // What was sealed with the old ones cannot be opened any more: every machine says "Pair it again".
        val store = user
        store.environments().forEach { store.deleteSecret(TOKEN + it.id) }
        val isSignedIn = store.secretKeys(StoredAccounts.PREFIX).isNotEmpty()
        if (connects) connect.keysAreNew()
        if (isSignedIn) notice("Signed out of T3. End this phone's sign-in in T3's account page, under devices")
        store.deleteSecrets(StoredAccounts.PREFIX)
        for (m in machines.values) m.post { m.retryNow() }
    }

    // Of the app's life

    fun foreground() {
        isForeground = true
        isToRest = false
        front.value = true
        inbox.cameBack()
        if (isBroken) openAgain(0)
        val away = System.nanoTime() - leftAt
        if (leftAt == 0L || away < STALE_NANOS) return wake()
        // Connections nobody used meanwhile are likely dead, and a request over one of them hangs until it is given up.
        val isAsked = engineIo {
            quietly {
                engine.dropIdle()
                connectHttp?.networkChanged()
            }
            wake()
        }
        if (!isAsked) wake()
    }

    @Volatile
    private var leftAt = 0L

    private fun wake() {
        if (!isForeground) return
        for (m in machines.values) m.post {
            m.foreground()
            if (m.status.state == SessionState.Idle) m.start()
        }
    }

    /** The user looks at something else: what waits is written. */
    fun background(screen: LaunchScreen? = null) {
        isForeground = false
        front.value = false
        leftAt = System.nanoTime()
        if (screen != null) cache.saveLaunch(screen)
        for (m in machines.values) m.post {
            m.background()
            updateUse(m)
        }
    }

    /** Release idle sockets after the grace period. Work in progress keeps its own machine. */
    fun rest() {
        isToRest = !isForeground
        if (isAwake) return
        for (m in machines.values) m.post { if (!isAwake) updateUse(m) }
    }

    fun networkLost() {
        offline = true
        for (m in machines.values) m.post { m.networkLost() }
    }

    fun networkChanged() {
        offline = false
        for (m in machines.values) m.post { m.networkChanged() }
        if (!synchronized(gate) { isStarted }) return
        engine.networkChanged()
        connectHttp?.let { engineIo(it::networkChanged) }
        // The app may have started without a network: the account's machines are asked for once there is one.
        if (connects && !isBroken) {
            engineIo { quietly { if (user.secretKeys(StoredAccounts.PREFIX).isNotEmpty()) connect.lookAgain() } }
            account.reconnected()
        }
    }

    // For the screens

    private val sends = ConcurrentHashMap<ThreadKey, Sends>()

    /** Of one thread: as long as the process lives. */
    fun sends(key: ThreadKey): Sends = sends.computeIfAbsent(key) { Sends(this, it) }

    private val calls = ConcurrentHashMap<String, LiveCalls>()

    /** Words for the new thread's field, before what stands there. */
    fun giveNew(text: String) {
        lane.execute {
            val id = newId()
            if (words.put(KeptWord(id, ThreadKey("", "new"), Drafts.NEW, Draft(text), WordsFrom.Unsent))) words.ready(id, Drafts.NEW)
        }
    }

    /** The machine's place for threads without a project; null when that was not to be had, which is said. */
    suspend fun scratch(environmentId: String): String? {
        val m = calls(environmentId)
        val answer = m.ask("projects.ensureScratch")
        val id = answer.value?.text("projectId")
        if (id == null) notice(answer.trouble(m.name) ?: "${m.name} cannot start threads without a project")
        else withTimeoutOrNull(SCRATCH_MILLIS) { projectList.first { all -> all.any { it.environmentId == environmentId && it.id == id } } }
        return id
    }

    /** Where the next new thread of that project works: a worktree that was made for it. Taken once. Main thread. */
    var givenPlace: GivenPlace? = null

    /** Makes a thread a captain after what the user is asked about it, and says what went wrong. Set by the screens (CaptainDesk.makeNow). */
    @Volatile
    var makeCaptain: suspend (ThreadKey) -> Boolean = { false }

    /** Words for a thread's field, before what stands there. */
    fun give(key: ThreadKey, text: String) {
        lane.execute {
            val id = newId()
            val field = Drafts.key(key.environmentId, key.threadId)
            if (words.put(KeptWord(id, key, field, Draft(text), WordsFrom.Unsent))) words.ready(id, field)
        }
    }

    /** Where another machine may reach this one, as far as the phone knows: not by the phone's own loopback. */
    fun addressesOf(environmentId: String): List<String> = machine(environmentId)?.let { Routes.decode(it.record.routesJson) }.orEmpty().filter { it.kind != RouteKind.Loopback }.mapNotNull { originOf(it.address) }.distinct()

    /** The machines of the phone, in the order of the inbox. */
    fun allCalls(): List<MachineCalls> = inbox.state.value.environments.map { calls(it.id) }

    /** What features ask of a machine. */
    fun calls(environmentId: String): MachineCalls = calls.computeIfAbsent(environmentId) { LiveCalls(this, it) }

    fun catalog(environmentId: String): ServerCatalog = machines[environmentId]?.catalog ?: ServerCatalog.EMPTY

    fun projectName(environmentId: String, projectId: String): String = projects.row(environmentId, projectId)?.name.orEmpty()

    fun projectPath(environmentId: String, projectId: String): String = projects.path(environmentId, projectId)

    fun saveTail(key: ThreadKey, tail: ThreadTail) = cache.saveTail(key.environmentId, key.threadId, tail)

    /** The tests end it; the app never does. */
    fun close() {
        // What a machine still has to save is saved before the file goes.
        val stopped = CountDownLatch(machines.size)
        for (m in machines.values) {
            if (!m.post { try { m.stop() } finally { stopped.countDown() } }) stopped.countDown()
            m.sync.shutdown()
        }
        stopped.await(5, TimeUnit.SECONDS)
        drafts.flush()
        keep.flush()
        filePool.shutdown()
        filePool.awaitTermination(2, TimeUnit.SECONDS)
        lane.submit { }.get()
        lane.shutdown()
        engine.close()
        cache.close()
        if (userFile.isInitialized()) user.close()
    }

    private companion object {
        const val SCRATCH_MILLIS = 8_000L
        const val STALE_NANOS = 30_000_000_000L
        const val TOKEN = "token:"
        val WAYLESS = Routes.encode(emptyList())
        const val FIRST_WAIT = 5_000L
        const val LAST_WAIT = 60_000L
        const val USER_AGENT = "TernCode/0.0.1 (Android; unofficial third-party client)"
        const val LABEL = "Tern Code (unofficial)"
        val IDENTITY = ClientIdentity(USER_AGENT, LABEL, "tern-0.0.1")
    }
}
