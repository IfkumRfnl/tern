package dev.terncode.net

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.PairingLink
import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Shelf : TokenShelf {
    val tokens = HashMap<String, String>()

    override fun read(environmentId: String) = tokens[environmentId]

    override fun write(environmentId: String, token: String) {
        tokens[environmentId] = token
    }

    override fun delete(environmentId: String) {
        tokens.remove(environmentId)
    }
}

/** Pairing and the life of a token against a machine that answers as T3's does. */
class AuthTest {
    private val machine = FakeMachine()
    private val nowMillis = AtomicLong(System.currentTimeMillis())
    private val engine = NetEngine(ClientIdentity("TernCode test", "Tern Code test (unofficial)", "tern-0"), ServerClock(nowMillis::get))
    private val key = SoftwareProofKey.generate()
    private val shelf = Shelf()
    private var issued = 0
    private var revoked = false
    private val good = HashSet<String>()
    private var descriptor = """{"environmentId":"env-1","label":"Desk","serverVersion":"1.0","orchestrationProtocolVersion":2,"capabilities":{"accessTokenRenewal":true}}"""

    private fun denied(reason: String = "invalid_credential", extra: String = "") = Told(401, """{"_tag":"EnvironmentAuthInvalidError","code":"auth_invalid","reason":"$reason"$extra,"traceId":"0123456789abcdef"}""")

    private fun token(): Told {
        val token = "token-${++issued}"
        good += token
        return Told(200, """{"access_token":"$token","token_type":"DPoP","expires_in":3600,"scope":"orchestration:read"}""")
    }

    private fun answer(request: Asked): Told = when (request.path) {
        "/.well-known/t3/environment" -> Told(200, descriptor)
        "/oauth/token" -> when {
            revoked -> denied()
            request.form["subject_token"] == "ONE-TIME" && issued == 0 -> token()
            request.form["subject_token"] == "ONE-TIME" -> denied()
            else -> token()
        }
        "/api/auth/websocket-ticket/rpc" -> if (!revoked && request.headers["authorization"]?.removePrefix("DPoP ") in good) Told(200, """{"ticket":"ticket-1"}""") else denied()
        else -> Told(404)
    }

    init { machine.handler = ::answer }

    private val base = machine.base.toHttpUrl()

    private fun pair(link: String = "${machine.base}pair#token=ONE-TIME", expected: String? = null) = Pairing(engine, shelf, key).pair(PairingLink.parse(link), expected)

    private fun auth() = EnvironmentAuth("env-1", engine, TokenRequests(engine, DpopProofs(key, engine.clock)), shelf)

    private fun ticket(auth: EnvironmentAuth = auth()) = auth.ticket(base, Cancelling())

    private fun tokens() = machine.asked.filter { it.path == "/oauth/token" }

    @AfterEach
    fun close() {
        engine.close()
        machine.close()
    }

    @Test
    fun `pairing asks who is there, then spends the code once with a proof of our key`() {
        val paired = pair()
        assertEquals("env-1", paired.descriptor.environmentId)
        assertEquals(machine.base, paired.route.address)
        assertEquals(listOf("/.well-known/t3/environment", "/oauth/token"), machine.asked.map { it.path })
        val request = tokens().single()
        assertEquals(key.publicKey.members.getValue("x"), FakeMachine.signedBy(request))
        val proof = checkNotNull(request.proof)
        assertEquals("POST" to "${machine.base}oauth/token", proof.string("htm") to proof.string("htu"))
        assertNull(proof["ath"])
        assertEquals("urn:t3:params:oauth:token-type:environment-bootstrap", request.form["subject_token_type"])
        assertEquals("Tern Code test (unofficial)", request.form["client_label"])
        assertEquals("TernCode test", request.headers["user-agent"])
        assertNotNull(shelf.tokens["env-1"])
        assertFalse("token-1" in MachineToken.decode(shelf.tokens.getValue("env-1")).toString())
    }

    private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.content

    @Test
    fun `the code is not spent on another machine, another protocol or an address in the clear`() {
        assertEquals("other_machine", assertThrows(ConnectFailure::class.java) { pair(expected = "env-2") }.code)
        descriptor = descriptor.replace("\"orchestrationProtocolVersion\":2", "\"orchestrationProtocolVersion\":3")
        assertEquals("unsupported_protocol", assertThrows(ConnectFailure::class.java) { pair() }.code)
        descriptor = "<html>sign in to this network</html>"
        assertEquals(ConnectFailure.NOT_THE_SERVICE, assertThrows(ConnectFailure::class.java) { pair() }.code)
        assertEquals("host_not_allowed", assertThrows(ConnectFailure::class.java) { pair("http://example.com/pair#token=ONE-TIME") }.code)
        assertEquals(0, tokens().size)
        assertTrue(shelf.tokens.isEmpty())
    }

    @Test
    fun `a token that is not bound to our key is not taken`() {
        machine.handler = { if (it.path == "/oauth/token") Told(200, """{"access_token":"t","token_type":"Bearer","expires_in":3600}""") else answer(it) }
        assertThrows(ConnectFailure::class.java) { pair() }
        assertTrue(shelf.tokens.isEmpty())
    }

    @Test
    fun `nothing is sent twice by itself, whatever the answer is`() {
        for (status in listOf(503, 408, 421, 500)) {
            machine.asked.clear()
            machine.handler = { if (it.path == "/oauth/token") Told(status, "{}", mapOf("retry-after" to "0")) else answer(it) }
            assertThrows(ConnectFailure::class.java) { pair() }
            assertEquals(1, tokens().size, "$status")
        }
        machine.asked.clear()
        machine.handler = { if (it.path == "/oauth/token") Told(200, silent = true) else answer(it) }
        assertThrows(ConnectFailure::class.java) { pair() }
        assertEquals(1, tokens().size, "a lost answer")
    }

    @Test
    fun `a failure says neither the code nor the address`() {
        machine.handler = { if (it.path == "/oauth/token") Told(400, """{"code":"auth_invalid","detail":"ONE-TIME ${machine.base}"}""") else answer(it) }
        val failure = assertThrows(ConnectFailure::class.java) { pair() }
        assertFalse("ONE-TIME" in failure.toString() || machine.port.toString() in failure.toString(), failure.toString())
    }

    @Test
    fun `a ticket is asked for with the token and a proof over both, and the address carries a proof over the ticket`() {
        pair()
        val url = ticket().url
        val request = machine.asked.last()
        assertEquals("DPoP token-1", request.headers["authorization"])
        assertEquals(dev.terncode.connect.base64Url(MessageDigest.getInstance("SHA-256").digest("token-1".toByteArray())), checkNotNull(request.proof).string("ath"))
        assertEquals(key.publicKey.members.getValue("x"), FakeMachine.signedBy(request))
        assertEquals("/ws", url.encodedPath)
        val names = listOf("wsTicket", "dpop", "clientSurface", "clientAppVersion", "clientDeviceType", "clientOs", "orchestrationProtocol", "clientCapabilities", "frameParts")
        assertEquals(names, url.queryParameterNames.toList())
        assertEquals(listOf("ticket-1", "mobile", "2", "settingsSecretReferences,httpUsageLimitSources", "1"), listOf("wsTicket", "clientSurface", "orchestrationProtocol", "clientCapabilities", "frameParts").map(url::queryParameter))
        val proof = checkNotNull(Asked("GET", "/ws", mapOf("dpop" to url.queryParameter("dpop")!!), emptyMap(), "").proof)
        assertEquals("GET" to "${machine.base}ws", proof.string("htm") to proof.string("htu"))
        assertEquals(dev.terncode.connect.base64Url(MessageDigest.getInstance("SHA-256").digest("ticket-1".toByteArray())), proof.string("ath"))
        assertEquals("[ticket]", ticket().toString())
    }

    @Test
    fun `every proof is new`() {
        pair()
        repeat(5) { ticket() }
        val ids = machine.asked.mapNotNull { it.proof?.string("jti") }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `without a token nothing is asked`() {
        assertThrows(NotPaired::class.java) { ticket() }
        shelf.tokens["env-1"] = "damaged"
        assertThrows(NotPaired::class.java) { ticket() }
        assertEquals(0, machine.asked.size)
    }

    @Test
    fun `a token is renewed in its last quarter, and kept before it is used`() {
        pair()
        nowMillis.addAndGet(2_690_000)
        machine.clockOffset = 2_690
        val auth = auth()
        ticket(auth)
        assertEquals(1, tokens().size)
        nowMillis.addAndGet(20_000)
        machine.clockOffset += 20
        machine.handler = { request ->
            if (request.path == "/api/auth/websocket-ticket/rpc") assertTrue("token-2" in shelf.tokens.getValue("env-1"))
            answer(request)
        }
        ticket(auth)
        val renewal = tokens().last()
        assertEquals("token-1", renewal.form["subject_token"])
        assertEquals("urn:ietf:params:oauth:token-type:access_token", renewal.form["subject_token_type"])
        assertNull(renewal.form["scope"])
        assertNull(renewal.form["client_label"])
        assertEquals("DPoP token-2", machine.asked.last().headers["authorization"])
        assertEquals(2, tokens().size)
        ticket(auth())
        assertEquals("DPoP token-2", machine.asked.last().headers["authorization"], "after a restart too")
    }

    @Test
    fun `an early renewal that fails does not stop a token that is still good, one that is over does`() {
        pair()
        nowMillis.addAndGet(3_000_000)
        machine.clockOffset = 3_000
        machine.handler = { if (it.path == "/oauth/token") Told(503) else answer(it) }
        ticket()
        assertEquals("DPoP token-1", machine.asked.last().headers["authorization"])
        nowMillis.addAndGet(700_000)
        machine.clockOffset += 700
        val sent = machine.count("/api/auth/websocket-ticket/rpc")
        assertThrows(ConnectFailure::class.java) { ticket() }
        assertEquals(sent, machine.count("/api/auth/websocket-ticket/rpc"), "a token known to be over is not sent")
        assertNotNull(shelf.tokens["env-1"], "it can be renewed when the machine is well again")
        machine.handler = ::answer
        ticket()
        assertEquals("DPoP token-2", machine.asked.last().headers["authorization"])
    }

    @Test
    fun `a token the machine does not know is renewed once, then used`() {
        pair()
        good.clear()
        ticket()
        assertEquals("DPoP token-2", machine.asked.last().headers["authorization"])
        assertEquals(2, machine.count("/api/auth/websocket-ticket/rpc"))
    }

    @Test
    fun `a pairing that was taken back ends, and nothing is sent with it again`() {
        pair()
        revoked = true
        val auth = auth()
        assertThrows(NotPaired::class.java) { ticket(auth) }
        assertTrue(shelf.tokens.isEmpty())
        val sent = machine.asked.size
        assertThrows(NotPaired::class.java) { ticket(auth) }
        assertThrows(NotPaired::class.java) { ticket(auth()) }
        assertEquals(sent, machine.asked.size)
    }

    @Test
    fun `only the machine's own word ends a pairing`() {
        pair()
        nowMillis.addAndGet(4_000_000)
        machine.clockOffset = 4_000
        val answers = listOf(
            Told(401, "<html>sign in to this network</html>"), Told(403, "{}"), Told(403, "", mapOf("cf-ray" to "x")), Told(401, """{"error":"x"}"""), Told(500, """{"code":"internal_error"}"""),
            Told(429, """{"code":"rate_limited"}"""), Told(302, "", mapOf("location" to "https://example.invalid/")), Told(200, "{}"), Told(200, "<html></html>"), Told(200, silent = true),
            denied("invalid_credential", ""","dpopFailureReason":"time_window""""), Told(403, """{"code":"connect_approval_pending"}"""),
        )
        for ((n, told) in answers.withIndex()) {
            machine.handler = { if (it.path == "/oauth/token") told else answer(it) }
            assertThrows(ConnectFailure::class.java, { ticket() }, "answer $n")
            assertNotNull(shelf.tokens["env-1"], "answer $n")
        }
        machine.handler = ::answer
        ticket()
    }

    @Test
    fun `a phone whose clock is wrong learns the machine's and asks once more`() {
        machine.clockOffset = 7_200
        machine.handler = { request ->
            val at = request.proof?.string("iat")?.toLong()
            val real = System.currentTimeMillis() / 1_000 + 7_200
            if (at != null && kotlin.math.abs(at - real) > 300) denied("invalid_credential", ""","dpopFailureReason":"time_window"""") else answer(request)
        }
        pair()
        assertEquals(1, tokens().size, "the descriptor's answer told the time")
        ticket()
        // And when the first answer is the refusal itself:
        engine.clock.learn(base, "Thu, 01 Jan 1970 00:00:00 GMT")
        machine.clockOffset = 14_400
        machine.handler = { request ->
            val at = request.proof?.string("iat")?.toLong()
            val real = System.currentTimeMillis() / 1_000 + 14_400
            if (at != null && kotlin.math.abs(at - real) > 300) denied("invalid_credential", ""","dpopFailureReason":"time_window"""") else answer(request)
        }
        val before = machine.count("/api/auth/websocket-ticket/rpc")
        ticket()
        assertEquals(before + 2, machine.count("/api/auth/websocket-ticket/rpc"))
    }

    @Test
    fun `a machine that does not renew`() {
        descriptor = descriptor.replace("\"accessTokenRenewal\":true", "\"accessTokenRenewal\":false")
        pair()
        nowMillis.addAndGet(3_500_000)
        machine.clockOffset = 3_500
        ticket()
        assertEquals(1, tokens().size)
        nowMillis.addAndGet(200_000)
        machine.clockOffset += 200
        assertThrows(NotPaired::class.java) { ticket() }
        assertEquals(1, tokens().size)
    }

    @Test
    fun `tokens and addresses are not in what can be printed`() {
        pair()
        assertNotEquals("", shelf.tokens.getValue("env-1"))
        assertEquals("[token]", MachineToken.decode(shelf.tokens.getValue("env-1")).toString())
        assertEquals("not paired", NotPaired().message)
    }
}
