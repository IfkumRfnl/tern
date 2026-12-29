package dev.terncode.account.rules

import dev.terncode.account.AccountPorts
import dev.terncode.account.Accounts
import dev.terncode.account.SignInFlow.Step
import dev.terncode.account.T3Account
import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.ConnectHttp
import dev.terncode.connect.ConnectIdentity
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.HostPolicy
import dev.terncode.connect.RelayMachine
import dev.terncode.connect.Secret
import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.MiniServer
import dev.terncode.connect.fake.Seen
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The rules of the real world, which loopback cannot show: public names and https. Nothing leaves the process; every
 * request, also one the host policy would have stopped later, is answered or refused here and written down.
 */
private class PublicWorld(var connectAddress: String = MACHINE) : AutoCloseable {
    val clerk = FakeClerk()
    val disk = Disk()
    val asked = CopyOnWriteArrayList<Pair<HttpUrl, Seen>>()
    var listedAddress = MACHINE
    var listed: (String) -> String = { it }
    var machineId = "env-1"
    var connectId = "env-1"
    var change: (HttpUrl) -> Answer? = { null }
    var endless: (HttpUrl) -> Boolean = { false }
    var endlessRead = 0L
    val config = ConnectConfig("pk_live_" + Base64.getEncoder().encodeToString("clerk.example.invalid$".toByteArray()), "t3-relay", "https://relay.example.invalid")
    val policy = HostPolicy(false).apply { allow(config.clerkUrl); allow(config.relayUrl) }
    private val clock = ServerClock()
    private val http = ConnectHttp(ConnectIdentity("TernCode/0.0.1 (JVM; unofficial third-party client)", "label"), policy, clock, base = OkHttpClient.Builder().addInterceptor(Interceptor { answer(it.request()) }))
    private val ports = AccountPorts(config, http, DpopProofs(SoftwareProofKey.generate(), clock), FakeVault(disk), "device-1", System::currentTimeMillis, { "acc-1" })
    val account: T3Account

    init {
        val flow = Accounts(ports).flow()
        flow.start(clerk.email)
        flow.choose("password")
        account = (flow.answer(Secret(clerk.password)) as Step.Done).account
    }

    override fun close() = clerk.close()

    val credentialSentTo get() = asked.filter { CREDENTIAL in it.second.body || CREDENTIAL in it.second.headers.toString() || CREDENTIAL in it.first.toString() }.map { it.first.toString() }
    val hosts get() = asked.map { it.first.host }.toSet()

    fun token() = account.machineToken(RelayMachine("env-1", "x", "none", MACHINE.toHttpUrl()))

    private fun answer(request: Request): Response {
        val url = request.url
        val body = Buffer().also { request.body?.writeTo(it) }.readUtf8()
        val query = url.queryParameterNames.associateWith { url.queryParameter(it).orEmpty() }
        val seen = Seen(request.method, url.encodedPath, query, request.headers.toMap().mapKeys { it.key.lowercase() }, body)
        asked.add(url to seen)
        val answer = change(url) ?: when (url.host) {
            "clerk.example.invalid" -> clerk.handler(seen)
            "relay.example.invalid" -> relay(url.encodedPath)
            else -> if (url.toString().startsWith(connectAddress.trimEnd('/')) || url.toString().startsWith(MACHINE)) machine(url.encodedPath) else throw IOException("no such host")
        }
        val content = if (endless(url)) Endless() else answer.body.toResponseBody()
        return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(answer.status).message("x").body(content)
            .apply { answer.headers.forEach { (k, v) -> header(k, v) } }.build()
    }

    private fun relay(path: String) = when (path) {
        MACHINES -> Answer(200, """{"environments":[${listed("""{"environmentId":"env-1","label":"x","endpoint":{"httpBaseUrl":"$listedAddress","wsBaseUrl":"wss://socket.example.invalid","providerKind":"cloudflare_tunnel"}}""")}]}""")
        EXCHANGE -> Answer(200, """{"access_token":"relay-token-1","token_type":"DPoP","expires_in":1800,"scope":"environment:connect environment:status"}""")
        else -> Answer(200, """{"environmentId":"$connectId","endpoint":{"httpBaseUrl":"$connectAddress","wsBaseUrl":"wss://socket.example.invalid","providerKind":"cloudflare_tunnel"},"credential":"$CREDENTIAL","expiresAt":"2026-01-01T00:00:00Z"}""")
    }

    private fun machine(path: String) = when (path) {
        "/.well-known/t3/environment" -> Answer(200, """{"environmentId":"$machineId","httpBaseUrl":"https://elsewhere.example.invalid","orchestrationProtocolVersion":2}""")
        "/oauth/token" -> Answer(200, """{"access_token":"machine-token-1","token_type":"DPoP","expires_in":3600,"scope":"orchestration:read"}""")
        else -> Answer(404, "{}")
    }

    /** A body of no known size that has no end. */
    private inner class Endless : ResponseBody() {
        private val spaces = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val n = minOf(byteCount, 8192L)
                endlessRead += n
                if (endlessRead > 64L * MIB) throw IOException("read on and on")
                sink.write(ByteArray(n.toInt()) { 32 })
                return n
            }
            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }.buffer()
        override fun contentType(): MediaType? = null
        override fun contentLength() = -1L
        override fun source(): BufferedSource = spaces
    }
}

private const val MACHINE = "https://machine.example.invalid"
private const val CREDENTIAL = "one-time-credential-synthetic"
private const val MIB = 1024 * 1024

/** T-0601 points 7, 13 and 14. */
class AddressTest {
    private val known = setOf("clerk.example.invalid", "relay.example.invalid", "machine.example.invalid")

    @Test
    fun `the descriptor is asked before the credential goes out, and only three hosts are`() = PublicWorld().use { w ->
        assertEquals(listOf("env-1"), w.account.machines().map { it.id })
        val access = w.token()
        assertEquals("$MACHINE/" to "machine-token-1", access.base.toString() to access.token.reveal())
        assertEquals(listOf("$MACHINE/oauth/token"), w.credentialSentTo)
        val order = w.asked.map { it.first.encodedPath }
        assertTrue(order.indexOf("/.well-known/t3/environment") in 0 until order.indexOf("/oauth/token"))
        assertEquals(known, w.hosts)
        assertTrue(w.policy.permits(MACHINE.toHttpUrl()))
        for (other in listOf("https://socket.example.invalid", "https://elsewhere.example.invalid", "https://other.example.invalid")) assertFalse(w.policy.permits(other.toHttpUrl()), other)
        assertEquals(setOf("https"), w.asked.map { it.first.scheme }.toSet())
    }

    @Test
    fun `another id, another machine's answer, or no id`() {
        val changes = listOf<PublicWorld.() -> Unit>(
            { machineId = "env-2" }, { machineId = "" }, { machineId = "ENV-1" }, { connectId = "env-2" },
            { change = { if (it.encodedPath.startsWith("/.well-known")) Answer(200, "{}") else null } },
            { change = { if (it.encodedPath.startsWith("/.well-known")) Answer(200, "<html>sign in to this network</html>") else null } },
            { change = { if (it.encodedPath.startsWith("/.well-known")) Answer(404, """{"environmentId":"env-1"}""") else null } },
        )
        for ((i, wrong) in changes.withIndex()) PublicWorld().use { w ->
            w.wrong()
            failure("$i") { w.token() }
            assertEquals(emptyList<String>(), w.credentialSentTo, "$i")
            assertFalse(w.disk.rows.keys.any { it.second.startsWith("machine:") })
            assertTrue(w.disk.rows.keys.any { it.second == "session" }, "$i: the account stays")
        }
    }

    @Test
    fun `http, this PC, userinfo, a path, a query or no address at all`() {
        val bad = listOf("http://machine.example.invalid", "http://192.0.2.1", "https://127.0.0.1:9", "http://127.0.0.1:9", "https://localhost", "https://t3.localhost", "https://127.8.9.1", "https://[::1]",
            "https://[::ffff:127.0.0.1]", "https://0.0.0.0", "https://u@machine.example.invalid", "https://u:p@machine.example.invalid", "https://machine.example.invalid/x", "https://machine.example.invalid/?a=1",
            "https://machine.example.invalid/#f", "https://relay.example.invalid@elsewhere.example.invalid", "file:///c:/x", "machine.example.invalid", "")
        for (address in bad) PublicWorld(address).use { w ->
            w.listedAddress = address
            failure(address) { w.token() }
            assertEquals(emptyList<String>(), w.credentialSentTo, address)
            assertEquals(setOf("clerk.example.invalid", "relay.example.invalid"), w.hosts, address)
            assertEquals(emptyList<String>(), w.account.machines().map { it.id }, address)
        }
    }

    /** The machine the caller holds is from the list or from the screen's memory: what it says is not believed either. */
    @Test
    fun `an address the caller brings is not contacted when the relay gives another`() = PublicWorld().use { w ->
        val held = RelayMachine("env-1", "x", "none", "https://elsewhere.example.invalid".toHttpUrl())
        runCatching { w.account.machineToken(held) }
        assertFalse(w.credentialSentTo.any { "elsewhere" in it })
        // reading: a machine token belongs to the address it was made at, also when the list gives a new one later.
        for (address in w.disk.written.filter { it.second == "machine:env-1" }.map { it.third.reveal() }) assertFalse("elsewhere" in address)
    }

    @Test
    fun `a redirect is not followed, by nobody`() = world {
        MiniServer().use { trap ->
            trap.handler = { Answer(200, """{"environmentId":"${machine.id}","access_token":"t","token_type":"DPoP","expires_in":3600,"scope":"","jwt":"a.b.c","environments":[]}""") }
            val account = signIn(start())
            clerk.rotating = false
            val one = one(account)
            for ((server, path) in listOf(clerk to SESSION_TOKEN, relay to MACHINES, relay to EXCHANGE, relay to "/connect", machine to "/.well-known/t3/environment", machine to MACHINE_TOKEN)) {
                for (status in listOf(302, 307, 308)) {
                    millis += 1_900_000
                    val before = count.machineToken
                    val fault = Fault(server, { it.endsWith(path) }) { Answer(status, "", mapOf("location" to trap.origin + path)) }
                    failure("$path $status") { account.machines(); account.machineToken(one) }
                    if (path != MACHINE_TOKEN) assertEquals(before, count.machineToken, "$path $status")
                    fault.restore()
                }
            }
            val flow = start().accounts.flow()
            clerk.before { Answer(307, "", mapOf("location" to trap.origin)) }
            assertTrue(flow.start(clerk.email) is Step.Stopped)
            assertEquals(emptyList<Seen>(), trap.seen.toList())
            assertTrue(disk.of(account.id).containsKey("session"))
        }
    }

    /** Everything an answer could smuggle a host in by. */
    @Test
    fun `no answer adds a host`() = PublicWorld().use { w ->
        val more = """"next":"https://evil.example.invalid/","redirect_url":"https://evil.example.invalid/","frontend_api":"evil.example.invalid","relayUrl":"https://evil.example.invalid","endpoint":{"httpBaseUrl":"https://evil.example.invalid/x"}"""
        w.listed = { """{"environmentId":"../../evil","endpoint":{"httpBaseUrl":"https://evil.example.invalid"}},$it,{"environmentId":"env-3","endpoint":{"httpBaseUrl":"http://evil.example.invalid"}}""" }
        w.change = { if (it.encodedPath == EXCHANGE) Answer(200, """{"access_token":"relay-token-1","token_type":"DPoP","expires_in":1800,"scope":"environment:connect environment:status",$more}""", mapOf("link" to "<https://evil.example.invalid>")) else null }
        assertEquals(listOf("env-1"), w.account.machines().map { it.id })
        w.token()
        assertEquals(known, w.hosts)
        assertFalse(w.policy.permits("https://evil.example.invalid".toHttpUrl()))
    }

    private val requests = listOf(At({ clerk }) { it.endsWith(SESSION_TOKEN) }, At({ relay }) { it == MACHINES }, At({ relay }) { it == EXCHANGE },
        At({ relay }) { it.endsWith("/connect") }, At({ machine }) { it.startsWith("/.well-known") }, At({ machine }) { it == MACHINE_TOKEN })

    @Test
    fun `an answer above one MiB is refused at every request`() {
        fun padded(answer: Answer, bytes: Int, with: String) = answer.body.trimEnd().removeSuffix("}").let { start ->
            val room = bytes - start.toByteArray().size - ""","pad":""}""".length
            Answer(answer.status, start + ""","pad":"""" + with.repeat(room / with.toByteArray().size) + "x".repeat(room % with.toByteArray().size) + "\"}", answer.headers)
        }
        for ((i, request) in requests.withIndex()) world {
            val account = signIn(start())
            clerk.rotating = false
            val one = one(account)
            millis += 120_000
            val large = listOf<(Answer) -> Answer>({ padded(it, MIB + 1, "x") }, { padded(it, MIB + 2, "é") }, { Answer(it.status, it.body, it.headers, announces = MIB + 1L) })
            for ((k, change) in large.withIndex()) {
                val fault = Fault(request.server(this), request.path, change)
                val before = count.machineToken
                val refused = failure("$i $k") { account.machines(); account.machineToken(one) }
                // Announced: not one byte of it has to be read to know.
                if (k == 2) assertEquals("too_large", refused.reason, "$i $k")
                if (i < 5) assertEquals(before, count.machineToken, "$i $k")
                fault.restore()
            }
            val fault = Fault(request.server(this), request.path) { padded(it, MIB - 1, "x") }
            account.machines()
            account.machineToken(one)
            fault.restore()
        }
        world {
            val flow = start().accounts.flow()
            clerk.before { r -> if (r.path == "/v1/client/sign_ins") Answer(200, " ".repeat(MIB + 1)) else null }
            assertTrue(flow.start(clerk.email) is Step.Stopped)
            assertTrue(disk.rows.isEmpty())
        }
    }

    @Test
    fun `an answer without an end is not read to it`() {
        for (path in listOf(SESSION_TOKEN, EXCHANGE, "/connect", "/.well-known/t3/environment", MACHINE_TOKEN)) PublicWorld().use { w ->
            w.endless = { it.encodedPath.endsWith(path) }
            assertEquals("too_large", failure(path) { w.token() }.reason, path)
            assertTrue(w.endlessRead <= MIB + 65_536, "$path: ${w.endlessRead} bytes")
        }
    }
}
