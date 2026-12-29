package dev.terncode.live

import dev.terncode.connect.ProofKey
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.protocol.model.TurnItem
import dev.terncode.store.EnvironmentRecord
import dev.terncode.store.StoreFiles
import dev.terncode.store.UserStore
import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.Cancellable
import dev.terncode.sync.ConfigurationValue
import dev.terncode.sync.EnvironmentLink
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.LinkSocket
import dev.terncode.sync.Route
import dev.terncode.sync.ServerConfig
import dev.terncode.sync.ServerTraits
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SocketTicket
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SyncStore
import dev.terncode.sync.SyncThread
import dev.terncode.sync.SyncTransport
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.thread.ThreadInput
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.asCoroutineDispatcher

/** A machine's other end, played by the test. Everything it does comes on the sync thread and never from inside a call. */
internal class PlayedMachine(val sync: SyncThread, val id: String) : EnvironmentLink, SyncTransport, SyncHttp {
    class Sent(val command: OutboxCommand, val reply: (OutboxReply?) -> Unit)

    val sent = CopyOnWriteArrayList<Sent>()
    val threads: MutableMap<String, StreamSink<ThreadInput>> = ConcurrentHashMap()

    /** Every subscription ever, in order. */
    val subscribed = CopyOnWriteArrayList<String>()
    val left = CopyOnWriteArrayList<String>()
    @Volatile
    var shellSink: StreamSink<ShellInput>? = null
    @Volatile
    var config: StreamSink<ConfigurationValue>? = null

    @Volatile
    var isThere = true

    @Volatile
    var asked = 0
    private var events: SocketEvents? = null

    private fun later(work: () -> Unit) = sync.execute { work() }

    override fun describe(route: Route, done: (LinkAnswer<dev.terncode.sync.Machine>) -> Unit): Cancellable {
        asked++
        later { done(if (isThere) LinkAnswer.Given(dev.terncode.sync.Machine(id, 2, null)) else LinkAnswer.Failed(dev.terncode.sync.SessionProblem.Unreachable)) }
        return Cancellable { }
    }

    override fun use(route: Route) = Unit

    override fun authorize(route: Route, done: (LinkAnswer<SocketTicket>) -> Unit): Cancellable {
        later { done(LinkAnswer.Given(object : SocketTicket {})) }
        return Cancellable { }
    }

    override fun open(route: Route, ticket: SocketTicket, events: SocketEvents): LinkSocket {
        this.events = events
        later { events.opened() }
        return object : LinkSocket {
            override val frames: Long get() = System.nanoTime()
            override fun ping() = Unit
            override fun configuration(sink: StreamSink<ConfigurationValue>) {
                config = sink
                later { sink.received(listOf(ConfigurationValue(ServerConfig(id, ServerTraits(null, true), CONFIG), CONFIG))) }
            }

            override fun dispatch(command: OutboxCommand, done: (OutboxReply?) -> Unit) {
                sent += Sent(command, done)
            }

            override fun close() {
                threads.clear()
                shellSink = null
            }
        }
    }

    /** The socket dies. */
    fun lose(comesBack: Boolean) {
        isThere = comesBack
        later { events?.closed() }
    }

    override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable {
        threads[request.threadId] = sink
        subscribed += request.threadId
        return Cancellable {
            if (threads.remove(request.threadId, sink)) left += request.threadId
        }
    }

    override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable {
        shellSink = sink
        return Cancellable { }
    }

    override fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) = later { done(null) }

    /** Null: the machine does not know the thread. */
    @Volatile
    var httpThread: (String) -> ThreadLoad = { ThreadLoad.Unavailable }

    override fun thread(threadId: String, done: (ThreadLoad) -> Unit) = later { done(httpThread(threadId)) }
    override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) = later { done(HistoryLoad.Failed("none")) }
    override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable {
        later { done(ShellLoad.Failed) }
        return Cancellable { }
    }

    fun shell(vararg values: String) = later { checkNotNull(shellSink) { "no shell" }.received(values.map(ShellInput::decode)) }

    fun thread(id: String, vararg values: String) = later { checkNotNull(threads[id]) { "nobody looks at $id" }.received(values.map(ThreadInput::decode)) }

    fun refuseThread(id: String) = later { checkNotNull(threads[id]).failed(StreamFailure.Refused("no", authorization = true)) }

    companion object {
        const val CONFIG = """{"version":1,"type":"snapshot","config":{"environment":{"environmentId":"env"},"providers":[{"instanceId":"ternFake","driver":"acpRegistry","displayName":"Fake","enabled":true,"installed":true,"status":"ready","models":[{"slug":"tern-fast","name":"Tern Fast","isDefault":true},{"slug":"tern-deep","name":"Tern Deep"}],"slashCommands":[],"skills":[]}],"settings":{"defaultRuntimeMode":"auto-accept-edits"}}}"""

        fun row(id: String, more: String = "") =
            """{"id":"$id","projectId":"p","title":"T $id","providerInstanceId":"ternFake","status":"completed","latestRunId":"r1","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"${if (more.isEmpty()) "" else ",$more"}}"""

        fun snapshot(vararg rows: String) =
            """{"kind":"snapshot","snapshot":{"schemaVersion":2,"snapshotSequence":1,"threads":[${rows.joinToString(",")}],"projects":[{"id":"p","title":"reef","workspaceRoot":"/x/reef"}]}}"""

        const val SYNCED = """{"kind":"synchronized"}"""
        fun asks(id: String, kind: String = "command") = """"pendingRuntimeRequest":{"id":"$id","kind":"$kind","createdAt":"2026-06-20T00:00:00.000Z"}"""

        /** A window of a thread: its messages, and a request that waits with an approval. */
        fun window(id: String, sequence: Int = 5, messages: List<String> = emptyList(), request: String? = null, prompt: String = "ls", run: String? = null, hasMore: Boolean = false): String {
            val records = messages.joinToString(",") { """{"id":"$it","threadId":"$id","role":"user","text":"words","createdAt":"2026-06-20T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"}""" }
            val requests = request?.let { """{"id":"$it","kind":"command","status":"pending","responseCapability":{"type":"live"},"createdAt":"2026-06-20T00:00:00.000Z"}""" }.orEmpty()
            val items = request?.let { """{"id":"i-$it","threadId":"$id","ordinal":1,"status":"pending","updatedAt":"2026-06-20T00:00:00.000Z","type":"approval_request","requestId":"$it","requestKind":"command","prompt":"$prompt"}""" }.orEmpty()
            val runs = run?.let { """{"id":"$it","threadId":"$id","ordinal":1,"status":"running","requestedAt":"2026-06-20T00:00:00.000Z"}""" }.orEmpty()
            return """{"kind":"snapshot","snapshotSequence":$sequence,"projection":{"thread":{"id":"$id","projectId":"p","title":"T $id","modelSelection":{"instanceId":"ternFake","model":"tern-fast"},"runtimeMode":"approval-required","interactionMode":"plan","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"},"runs":[$runs],"messages":[$records],"runtimeRequests":[$requests],"turnItems":[$items],"visibleTurnItems":[],"updatedAt":"u"},"hasMoreHistory":$hasMore}"""
        }
    }
}

/** An outbox that can fail. */
internal class PlayedOutbox : OutboxStore {
    val rows = LinkedHashMap<String, OutboxRow>()

    @Volatile
    var isFull = false

    override fun writeAll(rows: List<OutboxRow>) {
        if (isFull) error("full")
        for (r in rows) this.rows[r.command.commandId] = r
    }

    override fun delete(commandId: String) {
        if (isFull) error("full")
        rows.remove(commandId)
    }

    override fun readAll(): List<OutboxRow> = rows.values.toList()
}

/** The whole backend with real files of its own, over machines that the test plays. The main thread is one like another. */
internal class Rig(val directory: File, private val outbox: PlayedOutbox = PlayedOutbox(), private val keepsRows: Boolean = false, var uploads: PlayedUploads? = null) : AutoCloseable {
    private val mainThread = Executors.newSingleThreadExecutor { Thread(it, "main").apply { isDaemon = true } }
    private val lane = Executors.newSingleThreadExecutor { Thread(it, "lane").apply { isDaemon = true } }
    val problems = CopyOnWriteArrayList<String>()
    val touched = CopyOnWriteArrayList<String>()
    private val real = JvmStoreFiles(directory)
    private val files = object : StoreFiles by real {
        override fun openUser(): app.cash.sqldelight.db.SqlDriver {
            touched += "user file"
            if (hasBrokenFile) error("the file does not open")
            return real.openUser()
        }
        override fun openCacheWriter() = real.openCacheWriter().also { touched += "cache" }
    }
    val backend = Backend(
        BackendPorts(
            files, directory,
            BackendKeys({ touched += "proof key"; KEY }, { touched += "storage key"; if (hasBrokenKeys) throw java.security.KeyStoreException("busy") else STORAGE }, { resets++ }),
            main = { work -> mainThread.execute { work() } }, isMain = { Thread.currentThread().name == "main" },
            problem = { what, e -> problems += "$what: $e" },
        ),
    )
    val notices: List<String> get() = backend.notices.all.value

    @Volatile
    var resets = 0

    /** The Keystore fails with what Java calls a checked exception. */
    @Volatile
    var hasBrokenKeys = false

    /** The user file does not open. */
    @Volatile
    var hasBrokenFile = false
    lateinit var played: PlayedMachine
    lateinit var machine: Machine

    /** Whether the process before this one died while it was connecting. */
    @Volatile
    var isMarked = false
    private val mark = object : dev.terncode.sync.ConnectMark {
        override val isSet get() = isMarked
        override fun set() {
            isMarked = true
        }
        override fun clear() {
            isMarked = false
        }
    }

    /** [isThere]: whether the machine answers. It is asked as soon as it is brought, before this returns or [start] does anything. */
    fun bring(id: String = "env", start: Boolean = true, isThere: Boolean = true): Rig {
        val record = EnvironmentRecord(id, "Sandbox", """[{"address":"${HostPolicy.ORIGIN}","source":"direct"}]""")
        val uploads = uploads
        machine = Machine(record, lane, { what, e -> problems += "$what: $e" }) { sync ->
            played = PlayedMachine(sync, id)
            MachineWires(played, played, played, if (keepsRows) backend.store(id, sync) else NoStore, outbox, { HostPolicy.Sandbox.allows(it) }, if (id == "env") mark else dev.terncode.sync.ConnectMark.None, uploads) { 0.0 }
        }
        played.isThere = isThere
        if (keepsRows) UserStore(real.openUser()).use { it.putEnvironment(record) }
        backend.bring(machine)
        if (start) backend.start()
        return this
    }

    /** A machine with rows, live. */
    fun live(vararg rows: String): Rig {
        bring()
        until("ready") { machine.isOnline && played.shellSink != null }
        played.shell(PlayedMachine.snapshot(*rows), PlayedMachine.SYNCED)
        until("rows") { backend.inbox.state.value.projects.isNotEmpty() && backend.inbox.state.value.environments.any { it.link.online } }
        return this
    }

    fun rows() = backend.inbox.state.value.sections.flatMap { it.rows }

    fun row(id: String) = rows().firstOrNull { it.key.threadId == id }

    val mainContext = mainThread.asCoroutineDispatcher()

    fun <T> onMain(work: () -> T): T = CompletableFuture.supplyAsync(work, mainThread).get(20, TimeUnit.SECONDS)

    fun <T> onSync(work: () -> T): T = CompletableFuture<T>().also { f -> machine.sync.execute { runCatching(work).fold(f::complete, f::completeExceptionally) } }.get(20, TimeUnit.SECONDS)

    /** Everything that was posted has run. */
    fun settle() = repeat(4) {
        onSync { }
        lane.submit { }.get(20, TimeUnit.SECONDS)
        onMain { }
        Thread.sleep(5)
    }

    /** Before there is a machine. */
    fun settleMain() = repeat(4) {
        onMain { }
        Thread.sleep(5)
    }

    fun until(what: String, millis: Long = 10_000, test: () -> Boolean) {
        val start = System.nanoTime()
        val limit = TimeUnit.MILLISECONDS.toNanos(millis)
        var attempts = 0
        while (!test()) {
            attempts++
            val elapsed = System.nanoTime() - start
            check(elapsed < limit) {
                val session = if (::machine.isInitialized) machine.status.state.toString() else "not started"
                val streams = if (::played.isInitialized) "${played.threads.size} active of ${played.subscribed.size}" else "none"
                "not in $millis ms: $what (waited ${TimeUnit.NANOSECONDS.toMillis(elapsed)} ms, $attempts checks, " +
                    "session $session, thread subscriptions $streams); problems $problems, notices $notices"
            }
            Thread.sleep(3)
        }
    }

    override fun close() {
        backend.close()
        mainThread.shutdown()
        lane.shutdown()
    }

    companion object {
        val KEY: ProofKey = SoftwareProofKey.generate()
        val STORAGE: SecretKey = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    }
}

private object NoStore : SyncStore {
    override fun loadThread(threadId: String, done: (dev.terncode.sync.thread.CachedThread?) -> Unit) = done(null)
    override fun saveThread(thread: dev.terncode.sync.thread.CachedThread, change: dev.terncode.sync.thread.ThreadChange) = Unit
    override fun removeThread(threadId: String) = Unit
    override fun loadShell(done: (dev.terncode.sync.shell.CachedShell?) -> Unit) = done(null)
    override fun saveShell(shell: dev.terncode.sync.shell.CachedShell, change: dev.terncode.sync.shell.ShellChange) = Unit
}
