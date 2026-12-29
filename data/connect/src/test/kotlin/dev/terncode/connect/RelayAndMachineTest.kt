package dev.terncode.connect

import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.FakeMachine
import dev.terncode.connect.fake.FakeRelay
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RelayAndMachineTest {
    private val clerk = FakeClerk()
    private val machine = FakeMachine()
    private val relay = FakeRelay(clerk, machine)
    private val config = ConnectConfig(clerk.publishableKey, "t3-relay", relay.origin)
    private val clock = ServerClock()
    private val http = ConnectHttp(ConnectIdentity("TernCode/0.0.1 (JVM; unofficial third-party client)", "Tern Code (unofficial) · test"),
        HostPolicy(true).apply { listOf(relay.origin, machine.origin).forEach { allow(it.toHttpUrl()) } }, clock)
    private val key = SoftwareProofKey.generate()
    private val proofs = DpopProofs(key, clock)
    private var millis = System.currentTimeMillis()
    private val client = RelayClient(http, config, proofs) { millis }
    private val token = { Secret(clerk.jwt("t3-code-relay")) }

    @AfterEach
    fun stop() { relay.close(); clerk.close(); machine.close() }

    @Test
    fun `the exchange asks for two scopes as t3-mobile and nothing else`() {
        val granted = client.exchange(token())
        assertEquals(listOf("environment:connect", "environment:status"), granted.scopes)
        assertEquals(1800L, granted.expiresInSeconds)
        val form = relay.seen.single().form
        assertEquals(setOf("grant_type", "subject_token", "subject_token_type", "requested_token_type", "resource", "scope", "client_id"), form.keys)
        assertEquals("environment:connect environment:status", form["scope"])
        assertEquals("t3-mobile", form["client_id"])
        assertEquals(relay.origin, form["resource"])
        assertFalse("mobile:registration" in relay.seen.single().body)
        assertNull(relay.seen.single().header("authorization"))
    }

    @Test
    fun `machines, connect, machine session, socket`() {
        val one = client.machines(token()).usable.single()
        assertEquals("cloudflare_tunnel", one.kind)
        val grant = client.connect(one, "device-1", token)
        val session = MachineClient(http, proofs, grant.httpBase)
        assertEquals(machine.id, session.descriptor().id)
        val issued = session.exchange(grant.credential)
        assertTrue("access:write" in issued.scopes)
        assertEquals("one_time_token", session.session(issued.token).bootstrapMethods.single())
        assertEquals("synthetic-tunnel-host.example.invalid", session.linkState(issued.token).tunnelHostname)
        val url = session.socketUrl(issued.token)
        assertTrue(url.queryParameter("dpop") != null && url.queryParameter("wsTicket") != null)
        assertNull(url.queryParameter("clientOwner"))
        val connect = relay.seen.last { it.path.endsWith("/connect") }
        assertEquals("""{"deviceId":"device-1","clientKeyThumbprint":"${key.publicKey.thumbprint}"}""", connect.body)
        val exchange = machine.seen.single { it.path == "/oauth/token" }.form
        assertEquals("Tern Code (unofficial) · test", exchange["client_label"])
        assertEquals("mobile", exchange["client_device_type"])
        assertEquals("Android", exchange["client_os"])
        assertFalse("scope" in exchange)
    }

    @Test
    fun `the relay token is reused for its lifetime and then exchanged again`() {
        val one = client.machines(token()).usable.single()
        repeat(3) { client.connect(one, "d", token) }
        assertEquals(1, relay.count("/v1/client/dpop-token"))
        millis += 1_796_000
        client.connect(one, "d", token)
        assertEquals(2, relay.count("/v1/client/dpop-token"))
    }

    @Test
    fun `a cached relay token the relay forgot is exchanged once`() {
        val one = client.machines(token()).usable.single()
        client.connect(one, "d", token)
        relay.forgetTokens()
        client.connect(one, "d", token)
        assertEquals(2, relay.count("/v1/client/dpop-token"))
        relay.refuseConnect = Answer(401, """{"code":"auth_invalid","reason":"invalid_bearer"}""")
        val before = relay.seen.size
        assertFailure("connect, HTTP 401, auth_invalid, invalid_bearer") { client.connect(one, "d", token) }
        assertEquals(before + 3, relay.seen.size) // connect, exchange, connect: then it stops
    }

    @Test
    fun `a fresh relay token that is refused is not exchanged again`() {
        val one = client.machines(token()).usable.single()
        relay.refuseConnect = Answer(401, """{"code":"auth_invalid","reason":"invalid_bearer"}""")
        val before = relay.seen.size
        assertFailure("connect, HTTP 401, auth_invalid, invalid_bearer") { client.connect(one, "d", token) }
        assertEquals(before + 2, relay.seen.size) // exchange, connect
    }

    @Test
    fun `a wrong audience is refused and not repeated`() {
        clerk.audience = "someone-else"
        assertFailure("machines, HTTP 401, auth_invalid, invalid_bearer") { client.machines(Secret(clerk.jwt("someone-else"))) }
        assertFailure("exchange, HTTP 401, auth_invalid, invalid_bearer") { client.exchange(Secret(clerk.jwt("someone-else"))) }
        assertEquals(2, relay.seen.size)
    }

    @Test
    fun `a clock that is ten minutes off is learned and the request repeated once`() {
        for (offset in listOf(600L, -600L)) {
            relay.clockOffsetSeconds = offset
            machine.clockOffsetSeconds = offset
            val before = relay.seen.size
            client.exchange(token())
            assertEquals(before + 2, relay.seen.size, "$offset")
        }
        val pairing = MachineClient(http, proofs, machine.origin.toHttpUrl()).exchange(Secret(machine.pairingCode()))
        assertEquals(3600L, pairing.expiresInSeconds)
    }

    @Test
    fun `a clock the Date header cannot explain is not repeated`() {
        relay.refuseExchange = Answer(401, """{"code":"auth_invalid","reason":"invalid_dpop","dpopFailureReason":"time_window"}""")
        assertFailure("exchange, HTTP 401, auth_invalid, time_window") { client.exchange(token()) }
        assertEquals(1, relay.seen.size)
    }

    @Test
    fun `relay refusals keep status, code and reason`() {
        val one = client.machines(token()).usable.single()
        relay.refuseConnect = Answer(403, """{"code":"environment_connect_not_authorized","reason":"managed_endpoint_mismatch","traceId":"00112233445566778899aabbccddeeff"}""")
        val failure = assertFailure("connect, HTTP 403, environment_connect_not_authorized, managed_endpoint_mismatch") { client.connect(one, "d", token) }
        assertEquals("00112233445566778899aabbccddeeff", failure.trace)
        relay.refuseConnect = Answer(502, """{"code":"environment_endpoint_unavailable","reason":"endpoint_request_failed"}""")
        assertFailure("connect, HTTP 502, environment_endpoint_unavailable, endpoint_request_failed") { client.connect(one, "d", token) }
        relay.refuseExchange = Answer(400, """{"code":"invalid_request"}""")
        assertFailure("exchange, HTTP 400, invalid_request") { client.exchange(token()) }
    }

    @Test
    fun `an answer with other scopes or an unbound token is not accepted`() {
        fun answer(type: String, scope: String) = Answer(200, """{"access_token":"t","token_type":"$type","expires_in":1800,"scope":"$scope"}""")
        relay.refuseExchange = answer("DPoP", "environment:connect environment:status mobile:registration")
        assertFailure("exchange, HTTP 200, unexpected_answer, scope") { client.exchange(token()) }
        relay.refuseExchange = answer("Bearer", "environment:connect environment:status")
        assertFailure("exchange, HTTP 200, unexpected_answer, token_type") { client.exchange(token()) }
        machine.tokenType = "Bearer"
        assertFailure("machine token, HTTP 200, unexpected_answer, token_type") { MachineClient(http, proofs, machine.origin.toHttpUrl()).exchange(Secret(machine.pairingCode())) }
    }

    @Test
    fun `a machine address off HTTPS or on this PC is refused when the relay is not`() {
        val known = client.machines(token()).usable.single()
        for (address in listOf("http://192.168.1.5:3773", "https://u@x.example.invalid", "https://x.example.invalid/path", "file:///c:/x")) {
            relay.machineAddress = address
            assertEquals(0, client.machines(token()).usable.size, address)
            assertFailure("connect, host_not_allowed, machine_address") { client.connect(known, "d", token) }
        }
        // The same rule with the sides swapped: a loopback relay may only name loopback machines.
        relay.machineAddress = "https://x.example.invalid"
        assertEquals(0, client.machines(token()).usable.size)
    }

    @Test
    fun `an entry that cannot be used is dropped and counted, and the others stay`() {
        val good = """"endpoint":{"httpBaseUrl":"${machine.origin}"}"""
        for (bad in listOf("""{"environmentId":"env-2","label":"x"}""", """{"environmentId":"../x",$good}""", """{"label":"x",$good}""", """{"environmentId":"env-2","endpoint":null}""",
            """{"environmentId":"env-2","endpoint":{"httpBaseUrl":"https://x.example.invalid"}}""", "7", "null")) {
            relay.extraMachine = bad
            val listed = client.machines(token())
            assertEquals(machine.id to 1, listed.usable.single().id to listed.unusable, bad)
        }
        relay.listed = false
        assertEquals(0 to 1, client.machines(token()).let { it.usable.size to it.unusable })
    }

    @Test
    fun `approval pending, then approved`() {
        val one = client.machines(token()).usable.single()
        machine.approvalRequired = true
        val session = MachineClient(http, proofs, machine.origin.toHttpUrl())
        val failure = assertFailure("machine token, HTTP 403, connect_approval_pending") { session.exchange(client.connect(one, "d", token).credential) }
        assertTrue(failure.isApprovalPending)
        assertFalse(failure.isBlock)
        machine.approvalRequired = false
        session.exchange(client.connect(one, "d", token).credential)
    }

    @Test
    fun `a credential for another key is useless`() {
        val credential = Secret(machine.mint(SoftwareProofKey.generate().publicKey.thumbprint))
        assertFailure("machine token, HTTP 401, auth_invalid, key_mismatch") { MachineClient(http, proofs, machine.origin.toHttpUrl()).exchange(credential) }
    }

    @Test
    fun `a pairing renews without scopes or labels, also when expired, until it is revoked`() {
        val session = MachineClient(http, proofs, machine.origin.toHttpUrl())
        machine.lifetime = 0
        val first = session.exchange(Secret(machine.pairingCode()), listOf("orchestration:read", "relay:read"))
        machine.lifetime = 3600
        assertEquals(listOf("orchestration:read", "relay:read"), first.scopes)
        assertFalse(session.session(first.token).authenticated)
        assertFailure("link state, HTTP 401, auth_invalid, invalid_credential") { session.linkState(first.token) }
        val renewed = session.renew(first.token)
        assertEquals(setOf("grant_type", "subject_token", "subject_token_type", "requested_token_type"), machine.seen.last().form.keys)
        assertTrue(session.session(renewed.token).authenticated)
        machine.revoked = true
        assertFailure("renewal, HTTP 401, auth_invalid, invalid_credential") { session.renew(renewed.token) }
    }

    private fun assertFailure(message: String, call: () -> Unit): ConnectFailure =
        assertThrows(ConnectFailure::class.java) { call() }.also { assertEquals(message, it.message) }
}
