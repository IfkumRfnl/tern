package dev.terncode.net

import dev.terncode.connect.ProvenMachine
import dev.terncode.connect.Secret
import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.Route
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SocketTicket
import dev.terncode.sync.SyncThread
import dev.terncode.sync.ThreadLoad
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A machine that is reached by a pairing and by T3 Connect: each way has its own token. */
class ConnectRouteTest {
    private val machine = FakeMachine()
    private val engine = NetEngine(ClientIdentity("TernCode test", "test", "tern-0"), ServerClock())
    private val sync = SyncThread({ Thread(it, "sync").apply { isDaemon = true } })
    private val shelf = Shelf().apply { tokens["env-1"] = MachineToken(Secret("paired-token"), System.currentTimeMillis() / 1_000 + 3_600, 3_600, true).encode() }
    private val good = CopyOnWriteArrayList(listOf("paired-token", "connect-1"))
    private val asked = CopyOnWriteArrayList<String>()
    private val access = object : ConnectAccess {
        val refused = CopyOnWriteArrayList<String>()

        @Volatile
        var next: String? = "connect-1"
        override fun token(route: String, environmentId: String, base: HttpUrl, isOver: () -> Boolean, proven: (HttpUrl) -> ProvenMachine?): ConnectToken? {
            asked += "$route $environmentId ${base.host}"
            return next?.let { ConnectToken(Secret(it), System.currentTimeMillis() + 1_000_000) }
        }

        override fun refused(route: String, environmentId: String, token: ConnectToken) {
            refused += token.secret.reveal()
            next = if (next == "connect-1") "connect-2" else next
        }
    }
    private val link = NetLink("env-1", engine, sync, shelf, SoftwareProofKey.generate(), access)
    private val direct = Route("direct:${machine.base}", machine.base)
    private val connect = Route("connect:acc-1:${machine.base}", machine.base)

    init {
        machine.admits = { it.headers["authorization"]?.removePrefix("DPoP ") in good }
        machine.handler = { r ->
            val token = r.headers["authorization"]?.removePrefix("DPoP ")
            when {
                token !in good -> Told(401, """{"_tag":"EnvironmentAuthInvalidError","code":"auth_invalid","reason":"invalid_credential","traceId":"0123456789abcdef"}""")
                r.path == "/api/auth/websocket-ticket/rpc" -> Told(200, """{"ticket":"ticket-1"}""")
                else -> Told(503)
            }
        }
    }

    @AfterEach
    fun close() {
        machine.close()
        engine.close()
        sync.shutdown()
    }

    private fun authorize(route: Route): LinkAnswer<SocketTicket> = CompletableFuture<LinkAnswer<SocketTicket>>().also { f -> sync.execute { link.authorize(route) { f.complete(it) } } }.get(20, TimeUnit.SECONDS)

    private fun used() = machine.asked.mapNotNull { it.headers["authorization"]?.removePrefix("DPoP ") }

    @Test
    fun `each way uses its own token, and neither the other's`() {
        assertTrue(authorize(direct) is LinkAnswer.Given)
        assertEquals(listOf("paired-token"), used())
        assertTrue(asked.isEmpty(), "a pairing asks no account")
        assertTrue(authorize(connect) is LinkAnswer.Given)
        assertEquals(listOf("paired-token", "connect-1"), used())
        assertEquals(listOf("connect:acc-1 env-1 127.0.0.1"), asked.toList())
        assertEquals(setOf("env-1"), shelf.tokens.keys)
        assertTrue("paired-token" in shelf.tokens.getValue("env-1"), "the shelf is the pairing's alone")
    }

    @Test
    fun `requests go with the token of the route in use`() {
        for ((route, token) in listOf(connect to "connect-1", direct to "paired-token", connect to "connect-1")) {
            val from = used().size
            val done = CompletableFuture<ThreadLoad>()
            sync.execute {
                link.use(route)
                link.http.thread("t") { done.complete(it) }
            }
            assertEquals(ThreadLoad.Unavailable, done.get(20, TimeUnit.SECONDS))
            assertEquals(listOf(token), used().drop(from))
        }
    }

    @Test
    fun `a token the machine refuses is asked for anew once, and the pairing is not touched`() {
        good.remove("connect-1")
        good += "connect-2"
        assertTrue(authorize(connect) is LinkAnswer.Given)
        assertEquals(listOf("connect-1", "connect-1", "connect-2"), used(), "with the upgrade, and for a ticket")
        assertEquals(listOf("connect-1"), access.refused.toList())
        good.remove("connect-2")
        assertEquals(SessionProblem.Unreachable, (authorize(connect) as LinkAnswer.Failed).problem)
        assertEquals(2, used().drop(3).size, "the same token is not tried twice for a ticket")
        assertTrue("paired-token" in shelf.tokens.getValue("env-1"))
    }

    @Test
    fun `an account that is signed out is not paired, and nothing is sent`() {
        access.next = null
        assertEquals(SessionProblem.NotPaired, (authorize(connect) as LinkAnswer.Failed).problem)
        assertTrue(used().isEmpty())
        // A route of no kind that is known gets no token either.
        for (id in listOf("r", "connect:${machine.base}", "Direct:x", "connect:a b:x")) assertEquals(SessionProblem.NotPaired, (authorize(Route(id, machine.base)) as LinkAnswer.Failed).problem, id)
        assertTrue(used().isEmpty())
        // Without accounts in this build too.
        val without = NetLink("env-1", engine, sync, shelf, SoftwareProofKey.generate())
        val answer = CompletableFuture<LinkAnswer<SocketTicket>>().also { f -> sync.execute { without.authorize(connect) { f.complete(it) } } }.get(20, TimeUnit.SECONDS)
        assertEquals(SessionProblem.NotPaired, (answer as LinkAnswer.Failed).problem)
        assertTrue(used().isEmpty(), "never with the pairing's token")
    }
}
