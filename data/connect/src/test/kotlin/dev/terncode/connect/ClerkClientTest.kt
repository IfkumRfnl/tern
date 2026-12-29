package dev.terncode.connect

import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ClerkClientTest {
    private val fake = FakeClerk()
    private val config = ConnectConfig(fake.publishableKey, "t3-relay", "http://127.0.0.1:9")
    private val saved = ArrayList<Secret>()
    private val http = ConnectHttp(ConnectIdentity("TernCode/0.0.1 (JVM; unofficial third-party client)", "label"), HostPolicy(true).apply { allow(config.clerkUrl) })
    private var clientId: String? = null
    private val clerk = ClerkClient(http, config, null, { clientId }, { clientId = it }) { saved.add(it) }

    @AfterEach
    fun stop() = fake.close()

    @Test
    fun `the instance's methods are read without sending a token`() {
        val environment = clerk.environment()
        assertEquals(listOf("email_code", "passkey", "password"), environment.firstFactors)
        assertEquals(listOf("email_code", "password"), environment.usable)
        assertEquals(listOf("totp"), environment.secondFactors)
        assertEquals(listOf("oauth_github"), environment.social)
        assertEquals(true, environment.nativeApi)
        assertEquals(true, environment.captchaAtSignUp)
        val request = fake.seen.single()
        assertEquals("GET", request.method)
        assertNull(request.header("authorization"))
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `email code`() {
        clerk.createClient()
        val started = clerk.start(fake.email)
        val factor = (started.next() as SignIn.Next.First).factors.first { it.strategy == "email_code" }
        clerk.prepareFirst(started, factor)
        val done = clerk.attemptFirst(started, "email_code", Secret(fake.emailCode)).next()
        assertEquals("sess_1", (done as SignIn.Next.Complete).sessionId)
        val attempt = fake.seen.last()
        assertEquals("/v1/client/sign_ins/sia_1/attempt_first_factor", attempt.path)
        assertEquals(mapOf("strategy" to "email_code", "code" to fake.emailCode), attempt.form)
    }

    @Test
    fun `password, then an authenticator code`() {
        fake.afterFirst = "needs_second_factor"
        fake.secondFactors = listOf("phone_code", "totp", "backup_code")
        clerk.createClient()
        val started = clerk.start(fake.email)
        val next = clerk.attemptFirst(started, "password", Secret(fake.password)).next() as SignIn.Next.Second
        assertEquals(listOf("totp", "backup_code"), next.factors.map { it.strategy })
        assertFalse(next.newDevice)
        assertTrue(clerk.attemptSecond(started, "totp", Secret(fake.totp)).next() is SignIn.Next.Complete)
    }

    @Test
    fun `a new device check is a second factor by email`() {
        fake.afterFirst = "needs_client_trust"
        fake.secondFactors = listOf("email_code")
        clerk.createClient()
        val started = clerk.start(fake.email)
        val next = clerk.attemptFirst(started, "password", Secret(fake.password)).next() as SignIn.Next.Second
        assertTrue(next.newDevice)
        clerk.prepareSecond(started, next.factors.single())
        assertTrue(clerk.attemptSecond(started, "email_code", Secret(fake.emailCode)).next() is SignIn.Next.Complete)
    }

    @Test
    fun `the device token is sent back as it came and follows each rotation`() {
        clerk.createClient()
        clerk.start(fake.email)
        clerk.start(fake.email)
        clerk.start(fake.email)
        assertEquals(listOf(null, "device-token-synthetic-0", "device-token-synthetic-0", "device-token-synthetic-1"), fake.seen.map { it.header("authorization") })
        assertEquals(listOf(Secret("device-token-synthetic-0"), Secret("device-token-synthetic-1")), saved)
    }

    @Test
    fun `the client is learned while signing in and never afterwards`() {
        val ids = ArrayList<String>()
        val known = ClerkClient(http, config, null, { ids.lastOrNull() }, { ids.add(it) }) { saved.add(it) }
        known.createClient()
        known.attemptFirst(known.start(fake.email), "password", Secret(fake.password))
        assertEquals(listOf("client_1"), ids)
        val held = saved.last()
        fake.rotating = false
        // A token that ended is answered with a fresh client, its token and an empty list: none of it is taken.
        val late = ClerkClient(http, config, Secret("device-token-ended"), { ids.lastOrNull() }, { ids.add(it) }) { saved.add(it) }
        assertNull(late.liveSessions())
        assertNull(late.liveSessions())
        assertEquals(listOf("device-token-ended", "device-token-ended"), fake.seen.takeLast(2).map { it.header("authorization") })
        assertEquals(listOf("client_1") to held, ids to saved.last())
        assertEquals(listOf("sess_1"), known.liveSessions())
    }

    @Test
    fun `only the newest device token is good`() {
        clerk.createClient()
        val first = saved.last()
        repeat(3) { clerk.start(fake.email) }
        assertTrue(saved.last() != first)
        for (stale in FakeClerk.Stale.entries) {
            fake.stale = stale
            val old = ClerkClient(http, config, first, { "client_1" }) {}
            if (stale == FakeClerk.Stale.REFUSED) assertFailure("client sessions, HTTP 401, authentication_invalid") { old.liveSessions() } else assertNull(old.liveSessions(), "$stale")
            assertFailure("sign out, HTTP 401, authentication_invalid") { old.removeSession("sess_1") }
        }
    }

    /** Something between us answers with a header of its own: the sign-in must not be lost for it. */
    @Test
    fun `a device token of a failed answer is taken only from Clerk's own error and from no other client`() {
        clerk.createClient()
        val held = saved.last()
        for (status in listOf(401, 403, 422, 502)) {
            fake.refuseAll = Answer(status, "{}", mapOf("authorization" to "device-token-foreign"))
            assertThrows(ConnectFailure::class.java) { clerk.start(fake.email) }
            assertThrows(ConnectFailure::class.java) { clerk.sessionToken("sess_1") }
            assertEquals(held, saved.last(), "$status")
        }
        // Another client's, in an answer that did not work: neither its token nor its name.
        fake.refuseAll = Answer(422, """{"client":{"id":"client_9"}}""", mapOf("authorization" to "device-token-foreign"))
        assertThrows(ConnectFailure::class.java) { clerk.start(fake.email) }
        assertEquals(held to "client_1", saved.last() to clientId)
        val named = """"errors":[{"code":"form_code_incorrect"}]"""
        fake.refuseAll = Answer(422, """{$named,"client":{"id":"client_9"}}""", mapOf("authorization" to "device-token-foreign"))
        assertThrows(ConnectFailure::class.java) { clerk.start(fake.email) }
        assertEquals(held to "client_1", saved.last() to clientId)
        // Its own: Clerk rotates on a wrong code too.
        fake.refuseAll = Answer(422, "{$named}", mapOf("authorization" to "device-token-rotated"))
        assertThrows(ConnectFailure::class.java) { clerk.start(fake.email) }
        assertEquals(Secret("device-token-rotated"), saved.last())
        fake.refuseAll = Answer(422, """{"client":{"id":"client_1"}}""", mapOf("authorization" to "device-token-next"))
        assertThrows(ConnectFailure::class.java) { clerk.start(fake.email) }
        assertEquals(Secret("device-token-next"), saved.last())
    }

    @Test
    fun `without a client on GET the sign-in creates it`() {
        fake.clientOnGet = false
        clerk.createClient()
        assertFalse(clerk.hasDeviceToken)
        clerk.start(fake.email)
        assertTrue(clerk.hasDeviceToken)
    }

    @Test
    fun `identity fields are Tern Code's own`() {
        fake.refuseAttempt = null
        clerk.environment()
        clerk.createClient()
        val started = clerk.start(fake.email)
        clerk.attemptFirst(started, "password", Secret(fake.password))
        clerk.sessionToken("sess_1")
        clerk.liveSessions()
        clerk.removeSession("sess_1")
        for (request in fake.seen) {
            assertEquals("TernCode/0.0.1 (JVM; unofficial third-party client)", request.header("user-agent"))
            assertEquals("1", request.header("x-mobile"))
            assertEquals("2026-11-18", request.header("clerk-api-version"))
            assertEquals(mapOf("_is_native" to "true"), request.query)
            for (absent in listOf("x-android-sdk-version", "x-package-name", "x-app-version", "x-clerk-client-id", "cookie", "origin", "referer"))
                assertNull(request.header(absent), absent)
            assertFalse(listOf(request.headers, request.body).toString().contains("t3tools", ignoreCase = true))
        }
    }

    @Test
    fun `the session token comes from T3's template`() {
        clerk.createClient()
        clerk.attemptFirst(clerk.start(fake.email), "password", Secret(fake.password))
        val token = JwtPeek(clerk.sessionToken("sess_1"))
        assertEquals(listOf("t3-code-relay"), token.audiences)
        assertEquals(60L, token.lifetimeSeconds)
        assertTrue("aud" in token.claimNames && "sub" in token.claimNames)
    }

    @Test
    fun `refusals keep their names`() {
        clerk.createClient()
        assertFailure("sign-in, HTTP 422, form_identifier_not_found") { clerk.start("other@example.invalid") }
        val started = clerk.start(fake.email)
        assertFailure("first factor, HTTP 422, form_password_incorrect") { clerk.attemptFirst(started, "password", Secret("wrong-password")) }
        fake.refuseAttempt = FakeClerk.error(422, "verification_expired")
        assertFailure("first factor, HTTP 422, verification_expired") { clerk.attemptFirst(started, "email_code", Secret("000000")) }
        fake.templateExists = false
        assertFailure("session token, HTTP 404, resource_not_found") { clerk.sessionToken("sess_1") }
        fake.refuseAttempt = FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "30"))
        assertEquals(30, assertFailure("first factor, HTTP 429, too_many_requests") { clerk.attemptFirst(started, "email_code", Secret("000000")) }.retryAfterSeconds)
    }

    @Test
    fun `an unsupported app is a block and nothing is repeated`() {
        fake.refuseAll = FakeClerk.error(403, "unsupported_app_version")
        assertTrue(assertFailure("environment, HTTP 403, unsupported_app_version") { clerk.environment() }.isBlock)
        assertEquals(1, fake.seen.size)
        fake.refuseAll = Answer(403, "<html>challenge</html>", mapOf("cf-mitigated" to "challenge"))
        assertTrue(assertFailure("client, HTTP 403, edge_refused") { clerk.createClient() }.isBlock)
        fake.refuseAll = FakeClerk.error(400, "captcha_missing_token")
        assertTrue(assertFailure("sign-in, HTTP 400, captcha_missing_token") { clerk.start(fake.email) }.isBlock)
        assertEquals(3, fake.seen.size)
    }

    @Test
    fun `an unknown step or no usable method stops with its name`() {
        clerk.createClient()
        for (status in listOf("needs_new_password", "needs_identifier", "needs_moon_phase")) {
            fake.afterFirst = status
            val state = clerk.attemptFirst(clerk.start(fake.email), "password", Secret(fake.password))
            assertTrue(assertFailure("sign-in, unsupported_step, $status") { state.next() }.isBlock)
        }
        fake.firstFactors = listOf("oauth_google", "passkey")
        assertFailure("sign-in, no_usable_method, needs_first_factor_oauth_google_or_passkey") { clerk.start(fake.email).next() }
        fake.firstFactors = listOf("password")
        fake.afterFirst = "needs_second_factor"
        fake.secondFactors = listOf("phone_code")
        assertFailure("sign-in, no_usable_method, needs_second_factor_phone_code") { clerk.attemptFirst(clerk.start(fake.email), "password", Secret(fake.password)).next() }
    }

    @Test
    fun `an id from the server cannot change the path`() {
        assertThrows(ConnectFailure::class.java) { SignIn(kotlinx.serialization.json.Json.parseToJsonElement("""{"id":"../sessions/x","status":"complete"}""") as kotlinx.serialization.json.JsonObject) }
        assertThrows(IllegalArgumentException::class.java) { clerk.sessionToken("a/../b") }
        assertTrue(fake.seen.isEmpty())
    }

    @Test
    fun `only the host of the publishable key is contacted`() {
        val other = ClerkClient(http, ConnectConfig("pk_test_" + java.util.Base64.getEncoder().encodeToString("127.0.0.1:9$".toByteArray()), "t3-relay", "http://127.0.0.1:9"), null) { saved.add(it) }
        assertFailure("client, host_not_allowed") { other.createClient() }
        assertEquals("127.0.0.1", "http://127.0.0.1:9".toHttpUrl().host)
    }

    private fun assertFailure(message: String, call: () -> Unit): ConnectFailure =
        assertThrows(ConnectFailure::class.java) { call() }.also { assertEquals(message, it.message) }
}
