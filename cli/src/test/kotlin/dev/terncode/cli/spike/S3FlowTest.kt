package dev.terncode.cli.spike

import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.jsonArray
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class S3FlowTest {
    @TempDir lateinit var dir: Path
    private lateinit var rig: Rig

    @BeforeEach
    fun start() { rig = Rig(dir) }

    @AfterEach
    fun stop() = rig.close()

    private fun user() = ScriptedTerminal()
        .on("enter. go on", "").on("How did it go", "n").on("Type yes", "yes").on("Type agree", "agree")
        .on("Email of your", rig.clerk.email).on("Which one", "2").on("Password", rig.clerk.password)
        .on("authenticator", rig.clerk.totp).on("sent to your email", rig.clerk.emailCode)

    @Test
    fun `the whole run, password and second factor, and nothing left behind`() {
        rig.clerk.afterFirst = "needs_second_factor"
        rig.clerk.secondFactors = listOf("totp")
        val user = user()
        assertEquals(0, rig.run("s3", user)) { user.screen.toString() }
        val expected = listOf("methods", "login", "token", "machines", "exchange", "connect", "connect-again", "logout")
        for (step in expected) assertEquals("passed", rig.outcomes()[step], step)
        assertEquals("skipped", rig.outcomes()["phone-sign-in"])
        assertEquals(listOf("email_code", "passkey", "password"), rig.last("methods").getValue("first_factors").jsonArray.map { it.toString().trim('"') })
        assertEquals("password", rig.last("login").text("first_factor"))
        assertEquals("totp", rig.last("login").text("second_factor"))
        assertEquals("60", rig.last("token").text("lifetime_s"))
        assertEquals("true", rig.last("token").text("audience_is_t3_code_relay"))
        assertEquals("1800", rig.last("exchange").text("lifetime_s"))
        assertEquals("3", rig.last("connect").text("threads"))
        assertEquals("1", rig.last("machines").text("machines"))
        assertTrue(rig.waited in 60 * 60_000L..62 * 60_000L) { "${rig.waited}" }
        assertEquals("true", rig.last("logout").text("remote_session_removed"))
        assertFalse(rig.clerk.sessionAlive)
        assertEquals(emptyList<Path>(), rig.stored())
        // One sign-in for both connections.
        assertEquals(1, rig.clerk.count("/v1/client/sign_ins"))
        rig.assertNoSecretIn("the screen", user.screen.toString())
    }

    @Test
    fun `no secret reaches the screen, the process output, the result file or the progress file`() {
        for (way in listOf("1", "2")) {
            rig.clerk.afterFirst = "needs_client_trust"
            rig.clerk.secondFactors = listOf("email_code")
            val user = user().on("Which one", way)
            var proven = false
            // While waiting for the re-check everything is stored: look at it then, raw.
            rig.onSleep = {
                if (!proven) {
                    val files = rig.stored()
                    assertEquals(setOf("s3.key", "s3.bin", "s3.state.json"), files.map { it.fileName.toString() }.toSet())
                    files.forEach { rig.assertNoSecretIn(it.fileName.toString(), String(Files.readAllBytes(it), Charsets.ISO_8859_1)) }
                    proven = true
                }
            }
            assertEquals(0, rig.run("s3", user)) { user.screen.toString() }
            assertTrue(proven)
            rig.assertNoSecretIn("the screen", user.screen.toString())
            rig.assertNoSecretIn("the result file", rig.resultText())
            rig.assertNoSecretIn("the process output", rig.console.toString())
            for (private in listOf("Synthetic PC", "127.0.0.1", rig.machine.id, "user_s", "@")) assertFalse(private in rig.resultText(), private)
            assertTrue(rig.secrets().size > 15)
        }
    }

    @Test
    fun `failures do not leak either`() {
        rig.clerk.refuseAttempt = Answer(422, """{"errors":[{"code":"${rig.clerk.password}","message":"${rig.clerk.password}"}]}""")
        val user = user().on("enter. go on", "", "", "q")
        assertEquals(75, rig.run("s3", user))
        assertEquals("unrecognised", rig.last("login").text("code"))
        rig.assertNoSecretIn("the screen", user.screen.toString())
        rig.assertNoSecretIn("the result file", rig.resultText())
        rig.assertNoSecretIn("the process output", rig.console.toString())
    }

    @Test
    fun `nothing is sent before yes, and no sign-in before agree`() {
        assertEquals(75, rig.run("s3", user().on("Type yes", "no")))
        assertTrue(rig.clerk.seen.isEmpty() && rig.relay.seen.isEmpty())
        assertEquals(75, rig.run("s3", user().on("Type agree", "ok")))
        assertEquals(listOf("/v1/environment"), rig.clerk.seen.map { it.path })
    }

    @Test
    fun `it resumes while waiting, without signing in again, also after a restart past the time`() {
        rig.onSleep = { if (rig.waited > 20 * 60_000) throw StopRequested() }
        assertEquals(75, rig.run("s3", user()))
        val signIns = rig.clerk.seen.size
        val first = rig.waited
        rig.onSleep = {}
        rig.millis += 10 * 60_000
        assertEquals(0, rig.run("s3", user().on("Email", "never@example.invalid")))
        assertEquals(1, rig.clerk.count("/v1/client/sign_ins"))
        assertTrue(rig.clerk.seen.size > signIns)
        assertTrue(rig.waited - first in 29 * 60_000L..32 * 60_000L) { "${rig.waited - first}" }
        assertEquals("passed", rig.outcomes()["connect-again"])
        assertEquals(emptyList<Path>(), rig.stored())
    }

    @Test
    fun `an unsupported app stops everything, by name, after one request`() {
        rig.clerk.refuseAll = FakeClerk.error(403, "unsupported_app_version")
        val user = user()
        assertEquals(0, rig.run("s3", user))
        assertEquals(1, rig.clerk.seen.size)
        assertTrue(rig.relay.seen.isEmpty())
        assertEquals(mapOf("methods" to "blocked", "logout" to "passed"), rig.outcomes())
        assertEquals("unsupported_app_version", rig.last("methods").text("code"))
        assertEquals("403", rig.last("methods").text("status"))
        assertTrue("does not work around" in user.screen)
    }

    @Test
    fun `native sign-in switched off, or an unknown required step, ends the attempt`() {
        rig.clerk.nativeApi = false
        rig.run("s3", user())
        assertEquals("native_api_disabled", rig.last("methods").text("code"))
        assertEquals(1, rig.clerk.seen.size)
        rig.clerk.nativeApi = true
        rig.clerk.afterFirst = "needs_moon_phase"
        rig.millis += 120_000
        Files.walk(rig.evidence).use { s -> s.filter(Files::isRegularFile).toList() }.forEach(Files::delete)
        rig.run("s3", user())
        assertEquals("blocked", rig.outcomes()["login"])
        assertEquals("needs_moon_phase", rig.last("login").text("reason"))
        assertEquals(1, rig.clerk.seen.count { it.path.endsWith("attempt_first_factor") })
        assertFalse("token" in rig.outcomes())
    }

    @Test
    fun `a wrong code may be typed three times, a rate limit is not repeated`() {
        rig.run("s3", user().on("Which one", "1").on("sent to your email", "000000").on("enter. go on", "", "", "q"))
        assertEquals(3, rig.clerk.seen.count { it.path.endsWith("attempt_first_factor") })
        assertEquals(1, rig.clerk.seen.count { it.path.endsWith("prepare_first_factor") })
        assertEquals("form_code_incorrect", rig.last("login").text("code"))
        rig.clerk.refuseAttempt = FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "30"))
        rig.run("s3", user().on("enter. go on", "", "q"))
        assertEquals(4, rig.clerk.seen.count { it.path.endsWith("attempt_first_factor") })
        assertEquals("30", rig.last("login").text("retry_after_s"))
        rig.pass(1)
        rig.clerk.refuseAttempt = FakeClerk.error(422, "verification_expired")
        rig.run("s3", user().on("enter. go on", "", "q"))
        assertEquals(5, rig.clerk.seen.count { it.path.endsWith("attempt_first_factor") })
        assertEquals("verification_expired", rig.last("login").text("code"))
    }

    @Test
    fun `waiting for approval shows T3's code, and goes on once approved`() {
        rig.machine.approvalRequired = true
        // Steps 1 to 5, connect (pending), then the user approves and presses Enter again.
        val user = object : Terminal {
            val inner = user()
            override fun show(text: String) = inner.show(text)
            override fun secret(prompt: String) = inner.secret(prompt)
            override fun ask(prompt: String): String {
                if ("pending" in inner.screen && "go on" in prompt) rig.machine.approvalRequired = false
                return inner.ask(prompt)
            }
        }
        assertEquals(0, rig.run("s3", user))
        val connects = rig.steps().filter { it.text("step") == "connect" }.map { it.text("outcome") }
        assertEquals(listOf("pending", "passed"), connects)
        assertTrue(Regex("code [2-9A-Z]{4}-[2-9A-Z]{4}").containsMatchIn(user.inner.screen))
        assertFalse(Regex("[2-9A-Z]{4}-[2-9A-Z]{4}").containsMatchIn(rig.resultText()))
    }

    @Test
    fun `a machine that says it is another one never sees the credential`() {
        rig.machine.reportedId = "env-other"
        rig.run("s3", user())
        assertEquals("other_machine", rig.last("connect").text("reason"))
        assertEquals(0, rig.machine.count("/oauth/token"))
    }

    @Test
    fun `the machine's address needs its own yes`() {
        assertEquals(75, rig.run("s3", user().on("Type yes", "yes", "no", "q")))
        assertTrue(rig.machine.seen.isEmpty())
        assertEquals(0, rig.relay.seen.count { it.path.endsWith("/connect") })
    }

    @Test
    fun `a wrong audience is named and stops before the relay`() {
        rig.clerk.audience = "someone-else"
        rig.run("s3", user().on("enter. go on", "", "", "", "q"))
        assertEquals("wrong_audience", rig.last("token").text("code"))
        assertTrue(rig.relay.seen.isEmpty())
    }

    @Test
    fun `a clock that is ten minutes off is corrected`() {
        rig.relay.clockOffsetSeconds = 600
        rig.machine.clockOffsetSeconds = 600
        rig.run("s3", user().on("How did it go", "q").on("enter. go on", "", "", "", "", "", "", "q"))
        assertEquals("passed", rig.outcomes()["connect"])
    }

    @Test
    fun `sub-steps work alone, and one that needs a sign-in says so without sending anything`() {
        assertEquals(75, rig.run("s3", user().on("enter. go on", "", "q"), "token"))
        assertEquals("not_signed_in", rig.last("token").text("code"))
        assertTrue(rig.clerk.seen.isEmpty())
        for (step in listOf("methods", "login", "token", "machines", "exchange", "connect")) assertEquals(0, rig.run("s3", user(), step), step)
        assertEquals(0, rig.run("s3", user(), "connect", "1"))
        assertEquals(75, rig.run("s3", user().on("enter. go on", "", "q"), "connect", "7"))
        assertEquals("no_such_machine", rig.last("connect").text("code"))
        val status = user()
        assertEquals(0, rig.run("s3", status, "status"))
        assertTrue("connect-again due in" in status.screen)
        assertEquals(0, rig.run("s3", user(), "logout"))
        assertEquals(emptyList<Path>(), rig.stored())
        assertFalse(rig.clerk.sessionAlive)
    }

    @Test
    fun `anything that could be a secret is refused as an argument`() {
        val user = user()
        for (words in listOf(listOf("login", "a@b.invalid"), listOf("login", "x", "y"), listOf("connect", "http://x"), listOf("connect", "1", "2")))
            assertEquals(64, rig.run("s3", user, *words.toTypedArray()))
        assertEquals(64, rig.run("s3", user, "nonsense"))
        assertTrue(rig.clerk.seen.isEmpty())
    }

    @Test
    fun `when signing out fails the files still go, and the user is told`() {
        assertEquals(0, rig.run("s3", user(), "login"))
        rig.clerk.refuseAll = Answer(503, "{}")
        val user = user().on("try again", "", "d")
        assertEquals(0, rig.run("s3", user, "logout"))
        assertEquals("false", rig.last("logout").text("remote_session_removed"))
        assertEquals("skipped", rig.last("logout").text("outcome"))
        assertTrue("Please end it by hand" in user.screen && "account page, devices" in user.screen)
        assertEquals(emptyList<Path>(), rig.stored())
    }

    @Test
    fun `the risk note is shown before anything is typed, and once`() {
        val user = user()
        rig.run("s3", user, "login")
        val text = user.screen.toString()
        assertTrue(text.indexOf("could, in principle, act against an account") in 1..<text.indexOf("Email of your T3 account"))
        val again = user()
        rig.run("s3", again, "login")
        assertFalse("in principle" in again.screen)
    }
}
