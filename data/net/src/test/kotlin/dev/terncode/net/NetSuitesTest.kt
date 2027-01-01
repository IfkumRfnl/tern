package dev.terncode.net

import dev.terncode.connect.PairingLink
import dev.terncode.connect.Secret
import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.protocol.frame.Envelope
import dev.terncode.protocol.frame.ServerFrame
import dev.terncode.sync.Cancellable
import dev.terncode.sync.ConfigurationValue
import dev.terncode.sync.EnvironmentSession
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.Route
import dev.terncode.sync.SessionPorts
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SyncClock
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.SyncStore
import dev.terncode.sync.SyncThread
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import dev.terncode.testing.net.Asked as AskedTicket
import dev.terncode.testing.net.FrameLimitSuite
import dev.terncode.testing.net.FrameLimitUnderTest
import dev.terncode.testing.net.ItemLookUpSuite
import dev.terncode.testing.net.ItemLookUpsUnderTest
import dev.terncode.testing.net.MachineScript
import dev.terncode.testing.net.PairedMachineUnderTest
import dev.terncode.testing.net.RefusalWireSuite
import dev.terncode.testing.net.Renewal
import dev.terncode.testing.net.TokenSuite
import dev.terncode.testing.outbox.Refusal
import dev.terncode.testing.outbox.Reply
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl

// The suites of :core:testing for the network, against a machine on loopback.

private fun reply(exit: String): Reply? = when (val reply = Replies.of(Envelope.parse("""{"_tag":"Exit","requestId":"1","exit":$exit}""") as ServerFrame.Exit)) {
    null -> null
    is OutboxReply.Accepted -> Reply.Accepted(reply.sequence)
    is OutboxReply.Refused -> Reply.Refused(reply.message, Refusal.valueOf(reply.kind.name))
}

class RefusalWireTest : RefusalWireSuite(::reply)

/** Time stands still until a test moves it, on the sync thread. */
private class HeldClock(private val sync: SyncThread) : SyncClock {
    private class Task(val run: () -> Unit) { var isCancelled = false }

    private val tasks = CopyOnWriteArrayList<Task>()

    override fun nowMillis() = 0L

    override fun after(delayMillis: Long, task: () -> Unit): Cancellable {
        val one = Task(task).also { tasks += it }
        return Cancellable { one.isCancelled = true }
    }

    fun runAll() = sync.execute {
        val due = tasks.toList()
        tasks.clear()
        for (task in due) if (!task.isCancelled) task.run()
    }
}

private class Items : ItemLookUpsUnderTest {
    private val rig = LinkRig { HeldClock(it) }
    private val socket = rig.open() as RpcSocket

    override fun ask(itemId: String, done: (String?) -> Unit) {
        val before = requests(itemId).size
        rig.on { rig.link.turnItem("t", itemId) { done(it?.id) } }
        rig.until("asked") { requests(itemId).size > before }
    }

    override fun timeOut() = (rig.clock as HeldClock).runAll()

    private fun requests(itemId: String) = rig.peer().frames.filter { it["tag"]?.jsonPrimitive?.content == Flags.TURN_ITEM && it.getValue("payload").jsonObject.getValue("itemId").jsonPrimitive.content == itemId }

    override fun answer(itemId: String) {
        for (request in requests(itemId)) {
            val before = socket.received
            val item = """{"id":"$itemId","threadId":"t","ordinal":1,"status":"completed","updatedAt":"x","type":"assistant_message","messageId":"m","text":"x","streaming":false}"""
            rig.peer().send("""{"_tag":"Exit","requestId":${request.getValue("id")},"exit":{"_tag":"Success","value":{"item":$item}}}""")
            rig.until("answered") { socket.received > before }
        }
    }

    override fun waiting() = socket.waiting

    override fun settle() = rig.settle()

    override fun close() = rig.close()
}

class ItemLookUpTest : ItemLookUpSuite(::Items)

private class Frames : FrameLimitUnderTest {
    private val rig = LinkRig()
    private val taken = CopyOnWriteArrayList<Int>()
    private val events = CopyOnWriteArrayList<String>()
    private var marks = 0
    override val limit = 100_000
    override val limitsBeforeInflating = false
    private val socket: RpcSocket

    init {
        rig.machine.extensions = "permessage-deflate; server_no_context_takeover; client_no_context_takeover"
        val url = "${rig.machine.base}ws".toHttpUrl()
        val told = object : SocketEvents {
            override fun opened() { events += "opened" }

            override fun closed() { events += "closed" }
        }
        socket = RpcSocket(rig.engine.decode, rig.sync, told, limit) { taken += it.length }.open(rig.engine.client(url), url)
        rig.until("opened") { events.isNotEmpty() }
    }

    override fun documentation() = File(checkNotNull(System.getProperty("tern.root")), "data/net/THREATS.md").readText()

    override fun send(bytes: ByteArray) {
        runCatching { rig.peer().write(bytes) }
    }

    /** Until a frame that is sent behind them has arrived, or the end. */
    override fun received(): List<Int> {
        runCatching { rig.peer().send(MARK) }
        marks++
        rig.until("what was sent") { isEnded() || taken.count { it == MARK.length } == marks }
        rig.settle()
        return taken.filter { it != MARK.length }
    }

    override fun isEnded() = "closed" in events

    override fun mostHeld(): Long? = null

    override fun close() {
        socket.close()
        rig.close()
    }

    private companion object { const val MARK = """{"_tag":"Mark"}""" }
}

class FrameLimitTest : FrameLimitSuite(::Frames)

private object NoStore : SyncStore {
    override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) = done(null)

    override fun saveThread(thread: CachedThread, change: ThreadChange) = Unit

    override fun removeThread(threadId: String) = Unit

    override fun loadShell(done: (CachedShell?) -> Unit) = done(null)

    override fun saveShell(shell: CachedShell, change: ShellChange) = Unit
}

private object NoRows : OutboxStore {
    override fun writeAll(rows: List<OutboxRow>) = Unit

    override fun delete(commandId: String) = Unit

    override fun readAll() = emptyList<OutboxRow>()
}

private class PairedMachine(private val script: MachineScript, token: String, isDue: Boolean) : PairedMachineUnderTest {
    private val machine = FakeMachine()
    private val key = SoftwareProofKey.generate()
    private val engine = NetEngine(ClientIdentity("TernCode test", "test", "tern-0"), ServerClock())
    private val sync = SyncThread({ Thread(it, "sync").apply { isDaemon = true } })
    private val route = Route("direct:${machine.base}", machine.base)
    private val statuses = CopyOnWriteArrayList<SessionStatus>()

    @Volatile
    private var isFailing = false

    @Volatile
    private var given = ""

    @Volatile
    private var session: EnvironmentSession? = null
    private var askedAtPairing = 0

    private val stored = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val shelf = object : TokenShelf {
        private fun check() = check(!isFailing) { "the shelf fails" }

        override fun read(environmentId: String) = check().let { stored[environmentId] }

        override fun write(environmentId: String, token: String) {
            check()
            stored[environmentId] = token
        }

        override fun delete(environmentId: String) {
            check()
            stored.remove(environmentId)
        }
    }
    private val link = NetLink(ENV, engine, sync, shelf, key)

    init {
        val now = System.currentTimeMillis() / 1_000
        stored[ENV] = MachineToken(Secret(token), if (isDue) now + 5 else now + 3_600, 3_600, true).encode()
        machine.handler = ::answer
        machine.admits = { "wsTicket" in it.query } // The suite is about tickets.
    }

    private fun denied() = Told(401, """{"_tag":"EnvironmentAuthInvalidError","code":"auth_invalid","reason":"invalid_credential","traceId":"0123456789abcdef"}""")

    private fun issued(token: String) = Told(200, """{"access_token":"$token","token_type":"DPoP","expires_in":3600}""")

    private fun answer(request: Asked): Told = when (request.path) {
        "/.well-known/t3/environment" -> Told(200, """{"environmentId":"$ENV","label":"Desk","serverVersion":"1.0","orchestrationProtocolVersion":2,"capabilities":{"accessTokenRenewal":true}}""")
        "/oauth/token" -> if (request.form["subject_token"] == CODE) issued(given) else when (val renewal = script.renew(request.form.getValue("subject_token"))) {
            is Renewal.Renewed -> issued(renewal.token)
            Renewal.Revoked -> denied()
            Renewal.Unavailable -> Told(503)
        }
        "/api/auth/websocket-ticket/rpc" -> if (script.ticket(request.headers.getValue("authorization").removePrefix("DPoP "))) Told(200, """{"ticket":"ticket"}""") else denied()
        else -> Told(404)
    }

    override fun held() = stored[ENV]?.let(MachineToken::decode)?.secret?.reveal()

    override fun ask(): AskedTicket {
        val answer = CompletableFuture<LinkAnswer<*>>()
        sync.execute { link.authorize(route) { answer.complete(it) } }
        return when (val it = answer.get(20, TimeUnit.SECONDS)) {
            is LinkAnswer.Given -> AskedTicket.Ticket(script.tickets.last())
            is LinkAnswer.Failed -> if (it.problem == SessionProblem.NotPaired) AskedTicket.NotPaired.also { run() } else AskedTicket.Failed
        }
    }

    /** The session finds out too, and gives up. */
    private fun run() {
        if (session != null) return
        val ports = SessionPorts(link, SyncPorts(link, link.http, NoStore, sync), NoRows, { it }, { 0.5 })
        val listener = object : EnvironmentSession.Listener {
            override fun changed(status: SessionStatus) { statuses += status }

            override fun configuration(value: ConfigurationValue) = Unit
        }
        sync.execute { session = EnvironmentSession(ENV, { listOf(route) }, ports, { _, _ -> }, listener).also { it.start() } }
        until { statuses.lastOrNull()?.state == SessionState.Blocked }
    }

    private fun until(test: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 5_000
        while (!test()) {
            if (System.currentTimeMillis() > end) return false
            Thread.sleep(5)
        }
        return true
    }

    override fun pair(token: String) {
        given = token
        askedAtPairing = script.tickets.size
        Pairing(engine, shelf, key).pair(PairingLink.parse("${machine.base}pair#token=$CODE"))
    }

    override fun asksByItself(): String? = if (until { script.tickets.size > askedAtPairing }) script.tickets.last() else null

    override fun shelfFails(isFailing: Boolean) {
        this.isFailing = isFailing
    }

    override fun close() {
        session?.let { running -> sync.execute { running.close() } }
        sync.shutdown()
        engine.close()
        machine.close()
    }

    private companion object {
        const val ENV = "env-1"
        const val CODE = "ONE-TIME"
    }
}

class TokenTest : TokenSuite(::PairedMachine)
