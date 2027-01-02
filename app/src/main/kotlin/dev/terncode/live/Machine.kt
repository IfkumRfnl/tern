package dev.terncode.live

import dev.terncode.connect.ProofKey
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.net.ConnectAccess
import dev.terncode.net.KnownRoute
import dev.terncode.net.MachineUploads
import dev.terncode.net.NetEngine
import dev.terncode.net.NetLink
import dev.terncode.net.Routes
import dev.terncode.net.SocketCalls
import dev.terncode.net.TokenShelf
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.TurnItem
import dev.terncode.store.CacheStore
import dev.terncode.store.EnvironmentRecord
import dev.terncode.sync.ConfigurationValue
import dev.terncode.sync.ConnectMark
import dev.terncode.sync.EnvironmentLink
import dev.terncode.sync.EnvironmentSession
import dev.terncode.sync.OlderCursor
import dev.terncode.sync.Route
import dev.terncode.sync.SessionPorts
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.SyncProblems
import dev.terncode.sync.SyncStore
import dev.terncode.sync.SyncThread
import dev.terncode.sync.SyncTransport
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxItem
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellState
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/** What all machines share. */
internal class MachineParts(
    val engine: NetEngine,
    val cache: CacheStore,
    val user: MachineUser,
    val shelf: TokenShelf,
    val key: ProofKey,
    val lane: Executor,
    val allows: (String) -> Boolean,
    val problems: (String, Throwable) -> Unit,
    val connect: ConnectAccess? = null,
    val insist: (String) -> Unit = {},
)

/** What a machine talks through and keeps its things in. The tests have their own. */
internal class MachineWires(
    val link: EnvironmentLink,
    val transport: SyncTransport,
    val http: SyncHttp,
    val store: SyncStore,
    val outbox: OutboxStore,
    val allows: (String) -> Boolean,
    val mark: ConnectMark = ConnectMark.None,
    val uploads: MachineUploads? = null,
    val insist: () -> Unit = {},
    val calls: SocketCalls? = null,
    val random: () -> Double = Math::random,
)

/** Told on the machine's sync thread, after the change. */
internal interface MachineWatcher {
    fun status(machine: Machine) = Unit
    fun catalog(machine: Machine) = Unit
    fun shell(machine: Machine, state: ShellState, change: ShellChange) = Unit

    /** A command appeared, changed its status or is gone. */
    fun command(machine: Machine, threadId: String, commandId: String) = Unit
}

/** A machine the phone is paired with: its thread, its connection, its threads and commands. [lane]: where its configuration is read, in order. */
internal class Machine(record: EnvironmentRecord, private val lane: Executor, private val problems: (String, Throwable) -> Unit, wiresOf: (SyncThread) -> MachineWires) {
    /** As it is stored: a new pairing changes it while the machine runs. */
    @Volatile
    var record: EnvironmentRecord = record
        private set
    val id: String = record.id
    val name: String get() = record.label
    val sync = SyncThread({ Thread(it, "tern-sync").apply { isDaemon = true } }, problems = SyncProblems { what, e -> problems(what, e) })
    internal val wires = wiresOf(sync)
    private val watchers = CopyOnWriteArrayList<MachineWatcher>()
    private lateinit var session: EnvironmentSession
    private var messageId: String? = null

    @Volatile
    var status = SessionStatus(SessionState.Idle)
        private set

    @Volatile
    var shell: ShellState = ShellState.EMPTY
        private set

    @Volatile
    var catalog: ServerCatalog = ServerCatalog.EMPTY
        private set
    /** How often it was tried again since it was last there. */
    @Volatile
    var retries = 0
        private set
    val isOnline: Boolean get() = status.state == SessionState.Ready

    val hub = ThreadHub({ session.sync }, problems)

    fun watch(watcher: MachineWatcher): AutoCloseable {
        watchers += watcher
        return AutoCloseable { watchers -= watcher }
    }

    /** Runs [work] on the sync thread; false when it has ended. */
    fun post(work: () -> Unit): Boolean = try {
        sync.execute { work() }
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    /** On the sync thread, before anything else: the outbox is read. */
    fun make() {
        val ports = SessionPorts(wires.link, SyncPorts(wires.transport, wires.http, wires.store, sync, SyncProblems { what, e -> problems(what, e) }), wires.outbox, ::nextId, wires.random, mark = wires.mark, ready = { ready(it) })
        session = EnvironmentSession(id, ::routes, ports, ::shellChanged, Listener())
    }

    /** Stored routes are read anew at every attempt, and one this build may not use is none. */
    internal fun routes(): List<Route> = Routes.inOrder(ways()).filter(::allows)

    /** Addresses the machine says it has in its networks. */
    @Volatile
    private var nearby: List<String> = emptyList()

    private fun ways(): List<KnownRoute> = own().let { it + Routes.learned(it, nearby) }

    private fun own(): List<KnownRoute> = Routes.decode(record.routesJson)

    val hasConnect: Boolean get() = own().any { it.source != KnownRoute.DIRECT }

    /** It is reached through a T3 account and was never paired directly. */
    val isOnlyConnect: Boolean get() = own().none { it.source == KnownRoute.DIRECT }

    /** One of its own routes, of a machine that is switched on, and an address this build may speak to. */
    fun allows(route: Route): Boolean = record.isEnabled && ways().any { it.route == route } && wires.allows(route.address)

    /** What is stored now counts from here on: a connection over a route that is not the machine's any more ends. [isOpen]: somebody looks. Sync thread. */
    fun renew(next: EnvironmentRecord, isOpen: Boolean = true) {
        require(next.id == id) { "another machine" }
        val previous = record
        record = next
        val routes = routes()
        val used = status.route
        val isIdle = status.state == SessionState.Idle
        if (!isIdle && (routes.isEmpty() || used != null && used !in routes)) {
            session.stop()
            wires.uploads?.stop()
            // Without a way it says so.
            if (record.isEnabled) session.start()
        } else if (isIdle) {
            if (isOpen && record.isEnabled) session.start()
        } else if (previous.routesJson != next.routesJson) {
            session.routesChanged()
            session.wanted()
        }
    }

    private fun nextId(prefix: String): String {
        if (prefix == MESSAGE) messageId?.let {
            messageId = null
            return it
        }
        return "$prefix-${UUID.randomUUID()}"
    }

    fun start() = session.start()

    fun stop() = session.stop()

    fun foreground() = session.foreground()

    fun networkChanged() = session.networkChanged()

    fun networkLost() = session.networkLost()

    fun backgroundUse(active: Boolean) = session.backgroundUse(active)

    fun hasPendingSend(): Boolean = session.sync.commands().any {
        when (session.sync.status(it)) {
            OutboxStatus.Queued, OutboxStatus.InFlight, OutboxStatus.Unknown -> true
            else -> false
        }
    }

    /** The user asks. */
    fun retryNow() {
        wires.insist()
        session.retryNow()
    }

    /** The user writes to it or opens a thread of it: see [EnvironmentSession.wanted]. */
    fun wanted() = session.wanted()

    fun background() = session.background()

    private fun tell(what: (MachineWatcher) -> Unit) {
        for (w in watchers) try {
            what(w)
        } catch (e: Exception) {
            problems("tell of a machine", e)
        }
    }

    private fun shellChanged(state: ShellState, change: ShellChange) {
        shell = state
        tell { it.shell(this, state, change) }
    }

    /** Of the lane. */
    private var read = ServerCatalog.EMPTY

    /** One value of the configuration stream, or what was kept of the last visit. Any thread. */
    fun configured(text: String, isKept: Boolean = false) = lane.execute {
        if (isKept && read !== ServerCatalog.EMPTY) return@execute
        val next = try {
            read.after(ServerCatalog.parse(text))
        } catch (e: RuntimeException) {
            problems("read a configuration", e)
            return@execute
        }
        if (next === read) return@execute
        read = next
        catalog = next
        val isElsewhere = next.directEndpoints != nearby
        nearby = next.directEndpoints
        post {
            if (isElsewhere && ::session.isInitialized) session.routesChanged()
            tell { it.catalog(this) }
        }
    }

    /** The body of a command as it may go out now, or null: see `OutboxPorts.ready`. Set before [make]. */
    @Volatile
    var ready: (OutboxCommand) -> String? = { it.payload }

    /** What a command waited for has come. Sync thread. */
    fun lookAgain() = session.sync.lookAgain()

    private val whenGone = HashMap<String, (Boolean) -> Unit>()

    /** Record the result before watchers see the command disappear. Sync thread. Post any follow-up work. */
    fun whenGone(commandId: String, work: (confirmed: Boolean) -> Unit) {
        whenGone[commandId] = work
    }

    private fun commandChanged(threadId: String, commandId: String) {
        try {
            if (commandStatus(commandId) == null) whenGone.remove(commandId)?.invoke(isConfirmed(commandId))
        } finally {
            tell { it.command(this, threadId, commandId) }
        }
    }

    private inner class Listener : EnvironmentSession.Listener {
        override fun changed(status: SessionStatus) {
            retries = session.retries
            this@Machine.status = status
            tell { it.status(this@Machine) }
        }

        override fun configuration(value: ConfigurationValue) = configured(value.text)

        override fun commandChanged(threadId: String, commandId: String) = this@Machine.commandChanged(threadId, commandId)
    }

    // Commands. Every one of them is in the store when the call returns, or the call throws and nothing has happened.

    /** [messageId] is the id that the bubble on the screen already has. */
    fun submit(command: NewCommand, messageId: String? = null): String {
        this.messageId = messageId
        try {
            return session.sync.submit(command)
        } finally {
            this.messageId = null
        }
    }

    fun commands(threadId: String): List<OutboxItem> = session.sync.commands(threadId)

    /** The threads that have commands on their way, with them. */
    fun commandsByThread(): Map<String, List<OutboxItem>> =
        session.sync.commands().mapNotNull { session.sync.command(it)?.threadId }.distinct().associateWith { commands(it) }

    fun commandStatus(commandId: String): OutboxStatus? = session.sync.status(commandId)

    fun retry(commandId: String) = session.sync.retry(commandId)

    /** It was done, and the outbox has forgotten it. */
    fun isConfirmed(commandId: String): Boolean = session.sync.isConfirmed(commandId)

    fun discard(commandId: String): Boolean = session.sync.discard(commandId)

    fun olderSettled(before: OlderCursor, limit: Int, done: (List<ShellThread>?) -> Unit) = wires.transport.olderSettled(before, limit, done)

    fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) = wires.transport.turnItem(threadId, itemId, done)

    companion object {
        private const val MESSAGE = "message"

        fun real(record: EnvironmentRecord, parts: MachineParts): Machine {
            lateinit var machine: Machine
            machine = Machine(record, parts.lane, parts.problems) { sync ->
                val link = NetLink(record.id, parts.engine, sync, parts.shelf, parts.key, parts.connect)
                MachineWires(GuardedLink(link) { machine.allows(it) }, link, link.http, parts.cache.environment(record.id, sync), parts.user.outbox(record.id), parts.allows, mark = parts.user.mark(record.id), uploads = link, calls = link, insist = { parts.insist(record.id) })
            }
            return machine
        }
    }
}
