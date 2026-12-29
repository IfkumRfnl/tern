package dev.terncode.connect

import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.FakeMachine
import dev.terncode.connect.fake.FakeRelay
import dev.terncode.connect.fake.MiniServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What OkHttp, proxies, odd addresses and answers from somebody else must not do. */
class NetworkRulesTest {
    private val identity = ConnectIdentity("TernCode/0.0.1 (JVM; unofficial third-party client)", "Tern Code (unofficial) · test")

    private fun http(server: MiniServer) = ConnectHttp(identity, HostPolicy(true).apply { allow(server.origin.toHttpUrl()) })

    private fun post(server: MiniServer) = Request.Builder().url(server.origin).post("a=1".toRequestBody()).build()

    @Test
    fun `OkHttp would repeat a 503 by itself, this client does not, and keeps the status`() = MiniServer().use { server ->
        server.handler = { Answer(503, "{}", mapOf("retry-after" to "0")) }
        OkHttpClient().newCall(post(server)).execute().close()
        assertEquals(2, server.seen.size, "the danger this test is about")
        server.seen.clear()
        val failure = assertThrows(ConnectFailure::class.java) { http(server).send("x", post(server)).orThrow("x") }
        assertEquals(503, failure.status)
        assertEquals(1, server.seen.size)
        server.handler = { Answer(408, "{}") }
        assertEquals(408, http(server).send("x", post(server)).status)
        assertEquals(2, server.seen.size)
    }

    @Test
    fun `OkHttp's follow-up logic never sees 421, 408 or 503, and the caller does`() {
        // 421 is only repeated on a coalesced connection, which loopback cannot make. So: what is above the seal sees.
        for (status in listOf(408, 421, 503)) {
            var above = 0
            val client = OkHttpClient.Builder().addInterceptor(NoRepeat.open)
                .addInterceptor(Interceptor { chain -> chain.proceed(chain.request()).also { above = it.code } })
                .addInterceptor(NoRepeat.seal).addInterceptor(canned(status, "{}")).build()
            client.newCall(Request.Builder().url("https://x.example.invalid").build()).execute().use { assertEquals(status, it.code) }
            assertEquals(500, above)
        }
        val real = ConnectHttp(identity, HostPolicy(true)).client
        assertTrue(real.networkInterceptors == listOf(NoRepeat.seal) && real.interceptors.first() === NoRepeat.open)
        // A server cannot hide an answer of its own behind the mark.
        val forged = OkHttpClient.Builder().addInterceptor(NoRepeat.open).addInterceptor(NoRepeat.seal).addInterceptor(canned(500, "{}", "tern-sealed-status" to "503")).build()
        forged.newCall(Request.Builder().url("https://x.example.invalid").build()).execute().use { assertEquals(500, it.code) }
    }

    @Test
    fun `a socket upgrade is not repeated either`() = MiniServer().use { server ->
        server.handler = { Answer(503, "{}", mapOf("retry-after" to "0")) }
        val ended = CountDownLatch(1)
        val listener = object : WebSocketListener() {
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = ended.countDown()
        }
        http(server).client.newWebSocket(Request.Builder().url("${server.origin}/ws").build(), listener)
        assertTrue(ended.await(10, TimeUnit.SECONDS))
        assertEquals(1, server.seen.size)
    }

    @Test
    fun `no proxy, whatever Java or Windows is set to`() = MiniServer().use { proxy ->
        MiniServer().use { server ->
            server.handler = { Answer(200, "{}") }
            val before = ProxySelector.getDefault()
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI) = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", proxy.port)))
                override fun connectFailed(uri: URI, address: SocketAddress, e: IOException) = Unit
            })
            try {
                runCatching { OkHttpClient().newCall(Request.Builder().url(server.origin).build()).execute().close() }
                assertTrue(proxy.seen.isNotEmpty(), "the danger this test is about")
                proxy.seen.clear()
                assertEquals(200, http(server).send("x", Request.Builder().url(server.origin).build()).status)
                assertTrue(proxy.seen.isEmpty())
            } finally {
                ProxySelector.setDefault(before)
            }
        }
    }

    @Test
    fun `a public relay may only name public https machines`() {
        val config = ConnectConfig("pk_live_" + Base64.getEncoder().encodeToString("clerk.example.invalid$".toByteArray()), "t3-relay", "https://relay.example.invalid")
        assertFalse(config.isLoopback)
        fun machines(address: String): RelayMachines {
            val body = """{"environments":[{"environmentId":"env-1","label":"x","endpoint":{"httpBaseUrl":"$address","providerKind":"cloudflare_tunnel"}}]}"""
            val http = ConnectHttp(identity, HostPolicy(false).apply { allow(config.relayUrl) }, base = OkHttpClient.Builder().addInterceptor(canned(200, body)))
            return RelayClient(http, config, DpopProofs(SoftwareProofKey.generate(), ServerClock())).machines(Secret("t"))
        }
        assertEquals("machine.example.invalid", machines("https://machine.example.invalid").usable.single().httpBase.host)
        for (bad in listOf("http://machine.example.invalid", "https://127.0.0.1:9", "http://127.0.0.1:9", "https://localhost", "https://t3.localhost", "https://localhost.",
            "https://127.8.9.1", "https://[::1]", "https://[::ffff:127.0.0.1]", "https://0.0.0.0", "https://u@machine.example.invalid", "https://machine.example.invalid/x", "x"))
            assertEquals(0 to 1, machines(bad).let { it.usable.size to it.unusable }, bad)
    }

    @Test
    fun `this PC is recognised under each of its names`() {
        for (own in listOf("127.0.0.1", "127.1.2.3", "localhost", "a.localhost", "[::1]", "[::]", "0.0.0.0", "localhost.")) assertTrue("http://$own/".toHttpUrl().isLoopback(), own)
        for (other in listOf("127.example.invalid", "localhost.example.invalid", "10.0.0.1", "128.0.0.1")) assertFalse("http://$other/".toHttpUrl().isLoopback(), other)
        val real = HostPolicy(loopbackAllowed = false)
        for (bad in listOf("https://127.1.2.3/", "https://t3.localhost/", "https://0.0.0.0/")) assertTrue(runCatching { real.allow(bad.toHttpUrl()) }.isFailure, bad)
    }

    @Test
    fun `what a sign-in page or another program answers is not a block`() = MiniServer().use { server ->
        val http = http(server)
        fun failure(answer: Answer): ConnectFailure {
            server.handler = { answer }
            return assertThrows(ConnectFailure::class.java) { http.send("x", post(server)).orThrow("x").json("x") }
        }
        assertEquals("not_the_service", failure(Answer(200, "<html>Welcome to the hotel</html>")).code)
        for (other in listOf(Answer(200, "<html>"), Answer(302, "", mapOf("location" to "http://portal.example.invalid")), Answer(403, "<html>Forbidden"), Answer(404, "Not found"), Answer(511, "<html>")))
            assertFalse(failure(other).isBlock, "${other.status} ${other.body}")
        // The service's own edge is recognised by its mark.
        assertEquals("edge_refused", failure(Answer(403, "<html>", mapOf("cf-ray" to "8f"))).code)
        assertTrue(failure(Answer(403, "<html>", mapOf("cf-ray" to "8f"))).isBlock)
        assertTrue(failure(Answer(403, """{"code":"unsupported_app_version"}""")).isBlock)
    }

    @Test
    fun `only a named no means that nothing was issued`() {
        for (status in listOf(400, 401, 403, 404, 422, 429)) assertTrue(ConnectFailure.of("x", status, """{"code":"auth_invalid"}""").refused, "$status")
        for (open in listOf(ConnectFailure.of("x", 502, """{"code":"auth_invalid"}"""), ConnectFailure.of("x", 403, "<html>"), ConnectFailure.of("x", 400, """{"code":"A B"}"""),
            ConnectFailure("x", 200, "unexpected_answer"), ConnectFailure("x", 302, "redirect_refused"), ConnectFailure("x", null, "network_timeout"), ConnectFailure("x", null, "network_error")))
            assertFalse(open.refused || open.notSent, open.message)
        for (stayed in listOf("network_refused", "network_name_not_found", "host_not_allowed", "wait_first")) assertTrue(ConnectFailure("x", null, stayed).notSent, stayed)
    }

    @Test
    fun `asked to come back later, nothing is sent before that`() = MiniServer().use { server ->
        var now = 1_800_000_000_000
        val kept = HashMap<String, Long>()
        var saves = 0
        fun client() = ConnectHttp(identity, HostPolicy(true).apply { allow(server.origin.toHttpUrl()) }, holds = RetryHolds({ now }, kept) { saves++ })
        server.handler = { Answer(429, "{}", mapOf("retry-after" to "30")) }
        assertEquals(30, assertThrows(ConnectFailure::class.java) { client().send("x", post(server)).orThrow("x") }.retryAfterSeconds)
        assertEquals(1, saves)
        now += 10_000
        val waiting = assertThrows(ConnectFailure::class.java) { client().send("x", post(server)) } // also in a new process
        assertEquals("wait_first" to 20, waiting.code to waiting.retryAfterSeconds)
        assertEquals(1, server.seen.size)
        now += 20_000
        server.handler = { Answer(503, "{}", mapOf("retry-after" to "Fri, 15 Jan 2027 08:01:00 GMT")) }
        client().send("x", post(server))
        assertEquals(2, server.seen.size)
        assertEquals(30, RetryHolds({ now }, kept).left(server.origin.toHttpUrl()))
        now += 31_000
        server.handler = { Answer(429, "{}") }
        client().send("x", post(server))
        assertEquals(60, RetryHolds({ now }, kept).left(server.origin.toHttpUrl()))
        assertNull(RetryHolds({ now }, kept).left("http://127.0.0.1:1/".toHttpUrl()))
        assertEquals(86_400, RetryHolds.seconds("999999999", now))
    }

    @Test
    fun `a locked account says for how long`() {
        val locked = ConnectFailure.of("first factor", 403, """{"errors":[{"code":"user_locked","meta":{"lockout_expires_in_seconds":1800}}]}""")
        assertEquals("user_locked" to 1800, locked.code to locked.retryAfterSeconds)
        assertFalse(locked.isBlock)
    }

    @Test
    fun `a missing field is not the same as no usable method`() {
        fun environment(text: String) = ClerkEnvironment(Json.parseToJsonElement(text) as JsonObject)
        assertEquals("user_settings", environment("{}").missing)
        assertEquals("attributes", environment("""{"user_settings":{}}""").missing)
        assertEquals("used_for_first_factor", environment("""{"user_settings":{"attributes":{"password":{"enabled":true}}}}""").missing)
        assertEquals("first_factors", environment("""{"user_settings":{"attributes":{"password":{"enabled":true,"used_for_first_factor":true}}}}""").missing)
        assertNull(environment("""{"user_settings":{"attributes":{}}}""").missing)
        fun next(text: String) = assertThrows(ConnectFailure::class.java) { SignIn(Json.parseToJsonElement(text) as JsonObject).next() }
        for (text in listOf("""{"id":"a","status":"needs_first_factor"}""", """{"id":"a","status":"needs_first_factor","supported_first_factors":null}""",
            """{"id":"a","status":"needs_first_factor","supported_first_factors":[{}]}""", """{"id":"a","status":"needs_first_factor","supported_first_factors":[{"strategy":"email_code"}]}""")) {
            assertEquals("incomplete_answer", next(text).code, text)
            assertFalse(next(text).isBlock)
        }
        assertEquals("no_usable_method", next("""{"id":"a","status":"needs_first_factor","supported_first_factors":[]}""").code)
    }

    @Test
    fun `sessions of the client are listed, or it fails`() = FakeClerk().use { fake ->
        val config = ConnectConfig(fake.publishableKey, "t3-relay", "http://127.0.0.1:9")
        var signedIn: String? = null
        val clerk = ClerkClient(ConnectHttp(identity, HostPolicy(true).apply { allow(config.clerkUrl) }), config, null, { signedIn }, { signedIn = it }) {}
        clerk.createClient()
        fake.rotating = false
        // Whoever signed in with no client gets one here, and it is not it.
        assertNull(ClerkClient(ConnectHttp(identity, HostPolicy(true).apply { allow(config.clerkUrl) }), config, null) {}.liveSessions())
        assertEquals(emptyList<String>(), clerk.liveSessions())
        fake.sessions["sess_1"] = "removed"
        fake.sessions["sess_2"] = "active"
        fake.sessions["sess_3"] = "a_new_status"
        assertEquals(listOf("sess_2", "sess_3"), clerk.liveSessions())
        val id = signedIn
        fake.clientOnGet = false
        assertNull(clerk.liveSessions()) // Clerk's answer for "no client"
        assertEquals(id, signedIn)
        for (bad in listOf("{}", """{"response":{}}""", """{"response":{"sessions":[]}}""", """{"response":{"id":"$id"}}""", """{"response":{"id":"$id","sessions":[1]}}""", """{"response":{"id":"$id","sessions":[{"id":"../x"}]}}""")) {
            fake.refuseAll = Answer(200, bad)
            assertThrows(ConnectFailure::class.java, { clerk.liveSessions() }, bad)
        }
    }

    @Test
    fun `a lost reply is not repeated and leaves the question open`() {
        val clerk = FakeClerk()
        val machine = FakeMachine()
        val relay = FakeRelay(clerk, machine)
        machine.loses = { it.path == "/oauth/token" }
        val client = MachineClient(http(machine), DpopProofs(SoftwareProofKey.generate(), ServerClock()), machine.origin.toHttpUrl())
        val failure = assertThrows(ConnectFailure::class.java) { client.exchange(Secret(machine.pairingCode())) }
        assertFalse(failure.refused || failure.notSent)
        assertEquals(1, machine.sessions.size)
        assertEquals(1, machine.count("/oauth/token"))
        listOf(relay, machine, clerk).forEach { it.close() }
    }

    private fun canned(status: Int, body: String, vararg headers: Pair<String, String>) = Interceptor { chain ->
        val response = Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x").body(body.toResponseBody())
        headers.forEach { (name, value) -> response.header(name, value) }
        response.build()
    }
}
