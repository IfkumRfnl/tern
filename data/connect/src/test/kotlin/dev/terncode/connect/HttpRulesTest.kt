package dev.terncode.connect

import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.MiniServer
import java.util.Base64
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HttpRulesTest {
    private val identity = ConnectIdentity("TernCode/0.0.1 (JVM; unofficial third-party client)", "Tern Code (unofficial) · test")

    @Test
    fun `the packaged values are T3's published ones`() {
        val config = ConnectConfig.packaged()
        assertEquals("https://clerk.t3.codes/", config.clerkUrl.toString())
        assertEquals("https://relay.t3.codes", config.relayIssuer)
        assertEquals("t3-relay", config.jwtTemplate)
        assertFalse(config.isLoopback)
    }

    @Test
    fun `Frontend API host, the cases of T3's relayAuth test`() {
        fun key(host: String) = "pk_test_" + Base64.getEncoder().encodeToString("$host$".toByteArray())
        assertEquals("https://clerk.t3.codes/", ConnectConfig.clerkUrl(key("clerk.t3.codes")).toString())
        for (bad in listOf("pk_test_", key("clerk.t3.codes/path"), key("user@evil.invalid"), key("a?b"), "sk_live_abc", "pk_live_%%%"))
            assertTrue(runCatching { ConnectConfig.clerkUrl(bad) }.isFailure, bad)
    }

    @Test
    fun `relay addresses that T3's client refuses are refused`() {
        for (bad in listOf("http://relay.example.invalid", "https://u:p@relay.example.invalid", "https://relay.example.invalid/x", "https://relay.example.invalid?q=1", "https://relay.example.invalid/#f", "relay", "ws://relay.example.invalid"))
            assertTrue(runCatching { ConnectConfig.secureOrigin(bad) }.isFailure, bad)
        assertEquals("https://relay.example.invalid", ConnectConfig("pk_test_Y2xlcmsudDMuY29kZXMk", "t", "https://relay.example.invalid/").relayIssuer)
    }

    @Test
    fun `plain http leaves this PC nowhere, and loopback only in tests and for the own machine`() {
        val real = HostPolicy(loopbackAllowed = false)
        for (bad in listOf("http://192.168.1.2:3773/", "http://example.invalid/", "http://127.0.0.1:9/", "https://127.0.0.1/", "http://localhost:9/"))
            assertEquals("host_not_allowed", assertThrows(ConnectFailure::class.java, { real.allow(bad.toHttpUrl()) }, bad).code)
        val local = HostPolicy(loopbackAllowed = true)
        assertTrue(runCatching { local.allow("http://192.168.1.2:3773/".toHttpUrl()) }.isFailure)
        local.allow("http://127.0.0.1:9/".toHttpUrl())
        assertTrue(local.permits("http://127.0.0.1:9/x".toHttpUrl()))
        for (other in listOf("http://127.0.0.1:10/", "http://localhost:9/", "https://127.0.0.1:9/")) assertFalse(local.permits(other.toHttpUrl()), other)
    }

    @Test
    fun `a host nobody agreed to is not contacted`() = MiniServer().use { server ->
        val http = ConnectHttp(identity, HostPolicy(true))
        val failure = assertThrows(ConnectFailure::class.java) { http.send("x", Request.Builder().url(server.origin).build()) }
        assertEquals("host_not_allowed", failure.code)
        assertTrue(server.seen.isEmpty())
    }

    @Test
    fun `redirects are not followed`() = MiniServer().use { target ->
        MiniServer().use { server ->
            server.handler = { Answer(302, "", mapOf("location" to "${target.origin}/steal")) }
            val http = http(server)
            http.policy.allow(target.origin.toHttpUrl())
            assertEquals("redirect_refused", assertThrows(ConnectFailure::class.java) { http.send("x", Request.Builder().url(server.origin).build()) }.code)
            assertTrue(target.seen.isEmpty())
        }
    }

    @Test
    fun `failures carry names only`() {
        val body = """{"code":"auth_invalid","reason":"invalid_dpop","dpopFailureReason":"time_window","traceId":"00112233445566778899aabbccddeeff","detail":"secret-detail"}"""
        val relay = ConnectFailure.of("exchange", 401, body)
        assertEquals("exchange, HTTP 401, auth_invalid, time_window", relay.message)
        assertTrue(relay.isClockProblem)
        assertNull(relay.cause)
        val odd = ConnectFailure.of("exchange", 400, """{"code":"eyJhbGciOi.J9 token"}""")
        assertEquals("exchange, HTTP 400, unrecognised", odd.message)
        assertEquals("x, HTTP 502, no_error_code", ConnectFailure.of("x", 502, "<html>secret</html>").message)
        assertTrue(ConnectFailure.of("x", 403, "<html>challenge</html>", edge = true).isBlock)
    }

    @Test
    fun `a network failure names no address`() {
        val http = ConnectHttp(identity, HostPolicy(true).apply { allow("http://127.0.0.1:1/".toHttpUrl()) })
        val failure = assertThrows(ConnectFailure::class.java) { http.send("x", Request.Builder().url("http://127.0.0.1:1/secret").build()) }
        assertEquals("x, network_refused", failure.message)
        assertNull(failure.cause)
    }

    @Test
    fun `the clock follows the Date header, per host, and ignores small or absurd differences`() {
        val clock = ServerClock { 1_800_000_000_000 }
        val a = "https://a.example.invalid/".toHttpUrl()
        assertTrue(clock.learn(a, "Fri, 15 Jan 2027 08:20:00 GMT"))
        assertEquals(1_800_000_000 + 1200, clock.epochSeconds(a))
        assertEquals(1_800_000_000, clock.epochSeconds("https://b.example.invalid/".toHttpUrl()))
        assertFalse(clock.learn(a, "Fri, 15 Jan 2027 08:20:03 GMT"))
        assertTrue(clock.learn(a, "Fri, 15 Jan 2027 08:00:04 GMT"))
        assertEquals(1_800_000_000, clock.epochSeconds(a))
        for (bad in listOf("Fri, 15 Jan 2038 08:20:00 GMT", "yesterday", null)) assertFalse(clock.learn(a, bad))
    }

    @Test
    fun `a secret does not print itself`() {
        val secret = Secret("top-secret-value")
        assertEquals("[secret]", "$secret")
        assertFalse("top" in listOf(secret).toString())
        assertTrue(runCatching { Secret("a\nb") }.exceptionOrNull()!!.message!!.let { "a" != it && "\n" !in it })
    }

    @Test
    fun `pairing links in every form T3 prints`() {
        for (text in listOf("http://192.168.1.20:3773/pair#token=ABCD2345EFGH", "http://192.168.1.20:3773/pair?token=ABCD2345EFGH",
            "t3code://pair?pairingUrl=http%3A%2F%2F192.168.1.20%3A3773%2Fpair%23token%3DABCD2345EFGH", "https://app.t3.codes/pair?host=http%3A%2F%2F192.168.1.20%3A3773#token=ABCD2345EFGH")) {
            val link = PairingLink.parse("  $text ")
            assertEquals("http://192.168.1.20:3773/", link.base.toString())
            assertEquals(Secret("ABCD2345EFGH"), link.credential)
            assertEquals(PairingLink.Kind.LAN, link.kind)
        }
        for (bad in listOf("", "hello", "http://192.168.1.20:3773/pair", "t3code://other?pairingUrl=x")) {
            val failure = assertThrows(ConnectFailure::class.java, { PairingLink.parse(bad) }, bad)
            assertEquals("bad_pairing_link", failure.code)
        }
        val kinds = mapOf("http://127.0.0.1:9" to "LOOPBACK", "https://pc.tail1.ts.net" to "TAILNET", "http://100.101.1.1:1" to "TAILNET", "http://100.200.1.1:1" to "PUBLIC",
            "http://10.1.1.1" to "LAN", "http://172.31.0.1" to "LAN", "http://172.32.0.1" to "PUBLIC", "http://my-pc:3773" to "LAN", "https://x.example.invalid" to "PUBLIC")
        for ((url, kind) in kinds) assertEquals(kind, PairingLink.kindOf(url.toHttpUrl()).name, url)
    }

    private fun http(server: MiniServer) = ConnectHttp(identity, HostPolicy(true).apply { allow(server.origin.toHttpUrl()) })
}
