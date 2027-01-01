package dev.terncode.sync

import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.shell.ShellIdentity

/** A network that does nothing until the test answers. */
class FakeLink : EnvironmentLink {
    class Asked<T>(val route: Route, val done: (LinkAnswer<T>) -> Unit) : Cancellable {
        var isCancelled = false

        override fun cancel() {
            isCancelled = true
        }
    }

    class Ticket : SocketTicket {
        var isDiscarded = false

        override fun discard() {
            isDiscarded = true
        }
    }

    val described = ArrayList<Asked<Machine>>()
    val authorized = ArrayList<Asked<SocketTicket>>()
    val sockets = ArrayList<FakeSocket>()
    var used: Route? = null

    override fun describe(route: Route, done: (LinkAnswer<Machine>) -> Unit) = Asked(route, done).also { described += it }

    override fun use(route: Route) {
        used = route
    }

    override fun authorize(route: Route, done: (LinkAnswer<SocketTicket>) -> Unit) = Asked(route, done).also { authorized += it }

    override fun open(route: Route, ticket: SocketTicket, events: SocketEvents): LinkSocket = FakeSocket(route, events).also { sockets += it }
}

class FakeSocket(val route: Route, val events: SocketEvents) : LinkSocket {
    override var frames = 0L

    /** Parts of a message that is not whole yet. */
    var bytes = 0L
    override val received get() = frames + bytes
    override var isBesideFile = false
    var pings = 0
    var isClosed = false

    /** It throws when something is sent. */
    var isBroken = false

    /** What a ping does. */
    var onPing: () -> Unit = {}
    var config: StreamSink<ConfigurationValue>? = null
    val dispatched = ArrayList<OutboxCommand>()
    val replies = LinkedHashMap<String, (OutboxReply?) -> Unit>()

    override fun ping() {
        check(!isClosed)
        pings++
        onPing()
    }

    override fun configuration(sink: StreamSink<ConfigurationValue>) {
        config = sink
    }

    override fun dispatch(command: OutboxCommand, done: (OutboxReply?) -> Unit) {
        check(!isClosed) { "sent on a closed socket" }
        check(!isBroken) { "broken" }
        dispatched += command
        replies[command.commandId] = done
    }

    override fun close() {
        isClosed = true
    }
}

class Rows : OutboxStore {
    val rows = LinkedHashMap<String, OutboxRow>()
    var isFull = false
    var onDelete: () -> Unit = {}
    var refuses: (OutboxRow) -> Boolean = { false }

    override fun writeAll(rows: List<OutboxRow>) {
        check(!isFull) { "disk full" }
        check(rows.none(refuses)) { "disk full" }
        for (row in rows) this.rows[row.command.commandId] = row
    }

    override fun delete(commandId: String) {
        check(!isFull) { "disk full" }
        onDelete()
        rows.remove(commandId)
    }

    override fun readAll() = rows.values.toList()
}

/** Survives the process. */
class FakeMark : ConnectMark {
    var isBroken = false
    var writes = 0

    override var isSet = false
        get() {
            check(!isBroken) { "broken" }
            return field
        }

    override fun set() {
        check(!isBroken) { "broken" }
        writes++
        isSet = true
    }

    override fun clear() {
        check(!isBroken) { "broken" }
        writes++
        isSet = false
    }
}

class SessionRig(var routes: List<Route> = listOf(LAN), ready: (OutboxCommand) -> String? = { it.payload }, val rows: Rows = Rows(), val store: FakeStore = FakeStore(), var random: Double = 0.5, val mark: FakeMark = FakeMark()) : EnvironmentSession.Listener {
    val clock = FakeClock()
    val link = FakeLink()
    val transport = FakeTransport()
    val http = FakeHttp()
    val told = ArrayList<SessionStatus>()
    val configurations = ArrayList<ConfigurationValue>()
    private var ids = 0
    val session = EnvironmentSession(
        ENV, { routes }, SessionPorts(link, SyncPorts(transport, http, store, clock, { _, _ -> }), rows, { "$it-${++ids}" }, { random }, mark, ready = ready), { _, _ -> }, this,
    )

    val state get() = session.status.state
    val problem get() = session.status.problem
    val socket get() = link.sockets.last()

    val commands = ArrayList<String>()
    var isThrowing = false

    override fun changed(status: SessionStatus) {
        told += status
        check(!isThrowing) { "the screen fails" }
    }

    override fun configuration(value: ConfigurationValue) {
        configurations += value
        check(!isThrowing) { "the screen fails" }
    }

    override fun commandChanged(threadId: String, commandId: String) {
        commands += commandId
        check(!isThrowing) { "the screen fails" }
    }

    fun describe(id: String = ENV, protocol: Int = 2, at: Int = link.described.size - 1) = link.described[at].done(LinkAnswer.Given(Machine(id, protocol, IDENTITY)))

    fun authorize() = link.authorized.last().done(LinkAnswer.Given(FakeLink.Ticket()))

    fun configure(id: String = ENV, of: FakeSocket = socket) {
        of.frames++
        of.config!!.received(listOf(ConfigurationValue(ServerConfig(id, ServerTraits(IDENTITY, true), "{}"), "{}")))
    }

    /** From wherever an attempt begins to a socket that is open. */
    fun opened(): FakeSocket {
        describe()
        authorize()
        socket.events.opened()
        return socket
    }

    fun ready(): FakeSocket = opened().also { configure() }

    fun started(): SessionRig = apply { session.start() }

    /** Brings the thread's stream to `synchronized` on the present socket. */
    fun synchronize(vararg values: String) {
        transport.threadSinks.last().received(values.map { dev.terncode.sync.thread.ThreadInput.decode(it) } + dev.terncode.sync.thread.ThreadInput.Synchronized)
    }

    companion object {
        const val ENV = "env-1"
        val LAN = Route("lan", "http://192.168.1.2")
        val TAILNET = Route("tailnet", "http://100.64.0.2", 1)
        val PUBLIC = Route("public", "https://example.invalid", 2)
        val IDENTITY = ShellIdentity("1.0.0", null, omitIdleSubagents = true, omitOlderSettled = true)
    }
}
