package dev.terncode.cli.spike

import dev.terncode.connect.fake.Answer
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** What may be left behind at a service is known, checked, or named. B2 (pairings) and B3 (the sign-in). */
class LeftoverTest {
    @TempDir lateinit var dir: Path
    private lateinit var rig: Rig

    @BeforeEach
    fun start() {
        rig = Rig(dir)
        rig.machine.tunnelHostname = "127.0.0.1:${rig.machine.port}"
    }

    @AfterEach
    fun stop() = rig.close()

    private fun link() = "${rig.machine.origin}/pair#token=${rig.machine.pairingCode()}"

    private fun s2(once: Boolean = false) = ScriptedTerminal().on("Type yes", "yes").on("^Pairing link", link()).also { if (once) it.on("enter. go on", "", "q") else it.on("enter. go on", "") }

    private fun s3() = ScriptedTerminal().on("enter. go on", "").on("Type yes", "yes").on("Type agree", "agree")
        .on("Email of your", rig.clerk.email).on("Which one", "2").on("Password", rig.clerk.password).on("sent to your email", rig.clerk.emailCode)

    private fun once(user: ScriptedTerminal) = user.on("enter. go on", "", "q")

    @Test
    fun `pairing twice keeps both, and one revoked is not all revoked`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals(0, rig.run("s2", s2(), "pair"))
        rig.machine.sessions[1].revoked = true
        val user = s2(once = true)
        assertEquals(75, rig.run("s2", user, "revoke"))
        assertEquals("false", rig.last("revoke").text("pair_revoked"))
        assertEquals("1", rig.last("revoke").text("still_held"))
        assertTrue("Pairing 1" in user.screen && "still valid" in user.screen)
        rig.machine.sessions[0].revoked = true
        assertEquals(0, rig.run("s2", s2(), "revoke"))
        assertEquals("2", rig.last("revoke").text("revoked"))
        assertEquals(0, rig.run("s2", s2(), "clean"))
        assertEquals("true", rig.last("clean").text("revocation_confirmed"))
    }

    @Test
    fun `cleaning with one of two revoked is not confirmed`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals(0, rig.run("s2", s2(), "pair"))
        rig.machine.sessions[1].revoked = true
        rig.run("s2", s2(once = true), "revoke")
        val user = s2()
        assertEquals(0, rig.run("s2", user, "clean"))
        assertEquals("false", rig.last("clean").text("revocation_confirmed"))
        assertTrue("Pairing 1" in user.screen && "Sharing & access" in user.screen)
    }

    @Test
    fun `the exchange is written down before it is sent`() {
        var saved: String? = null
        var counted = false
        val real = rig.machine.handler
        rig.machine.handler = { r ->
            if (r.path == "/oauth/token" && saved == null) {
                saved = rig.vault("s2")["pairing.1"]?.reveal()
                counted = "\"sent\":1" in Files.readString(rig.home.resolve("s2.state.json"))
            }
            real(r)
        }
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertTrue(saved.orEmpty().contains("\"SENT\"") && counted) { "$saved $counted" }
    }

    @Test
    fun `a lost reply is a possible leftover, named with what to revoke`() {
        rig.machine.loses = { it.path == "/oauth/token" }
        val user = s2(once = true)
        assertEquals(75, rig.run("s2", user, "pair"))
        assertEquals(1, rig.machine.sessions.size) // the server has acted
        assertEquals("true", rig.last("pair").text("possible_leftover"))
        assertTrue("may have made a pairing anyway" in user.screen && "tern-spike" in user.screen)
        rig.machine.loses = { false }
        // A later, good pairing that is revoked does not hide it.
        assertEquals(0, rig.run("s2", s2(), "pair"))
        rig.machine.revoked = true
        assertEquals(75, rig.run("s2", s2(once = true), "revoke"))
        val last = s2()
        assertEquals(0, rig.run("s2", last, "clean"))
        assertEquals("false", rig.last("clean").text("revocation_confirmed"))
        assertEquals("1", rig.last("clean").text("possible_leftovers"))
        assertTrue("possible leftover" in last.screen)
        rig.assertNoSecretIn("the result file", rig.resultText())
    }

    @Test
    fun `a token of a refused shape is a possible leftover too`() {
        for (type in listOf("Bearer", "")) {
            rig.machine.tokenType = type
            rig.run("s2", s2(once = true), "pair")
            assertEquals("true", rig.last("pair").text("possible_leftover"))
        }
        rig.run("s2", s2(), "clean")
        assertEquals("2", rig.last("clean").text("possible_leftovers"))
        assertEquals("false", rig.last("clean").text("revocation_confirmed"))
    }

    @Test
    fun `a clear refusal leaves nothing, and is no leftover`() {
        val used = link()
        assertEquals(0, rig.run("s2", s2().on("^Pairing link", used), "pair"))
        rig.run("s2", s2(once = true).on("^Pairing link", used), "pair")
        assertEquals("invalid_credential", rig.last("pair").text("reason"))
        assertEquals("false", rig.last("pair").text("possible_leftover"))
        rig.machine.revoked = true
        assertEquals(0, rig.run("s2", s2(), "revoke"))
        rig.run("s2", s2(), "clean")
        assertEquals("true", rig.last("clean").text("revocation_confirmed"))
        assertEquals("1", rig.last("clean").text("not_issued"))
    }

    @Test
    fun `a lost renewal changes nothing, its session is still checked`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        rig.machine.loses = { it.path == "/oauth/token" }
        assertEquals(75, rig.run("s2", s2(once = true), "recheck"))
        rig.machine.loses = { false }
        rig.machine.revoked = true
        assertEquals(0, rig.run("s2", s2(), "revoke"))
        assertEquals("true", rig.last("revoke").text("pair_revoked"))
    }

    @Test
    fun `another server at the same address does not count as revoked`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        val real = rig.machine.handler
        rig.machine.handler = { r ->
            if (r.path == "/oauth/token") Answer(401, """{"code":"auth_invalid","reason":"invalid_credential"}""")
            else Answer(200, """{"environmentId":"env-another"}""")
        }
        assertEquals(75, rig.run("s2", s2(once = true), "revoke"))
        assertEquals("other_machine", rig.last("revoke").text("code"))
        assertEquals("1", rig.last("revoke").text("still_held"))
        rig.machine.handler = real
        rig.machine.revoked = true
        assertEquals(0, rig.run("s2", s2(), "revoke"))
    }

    @Test
    fun `an exchange whose record is gone is still counted`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        for (file in listOf("s2.bin", "s2.key")) Files.delete(rig.home.resolve(file))
        assertEquals(0, rig.run("s2", s2(), "clean"))
        assertEquals("false", rig.last("clean").text("revocation_confirmed"))
        assertEquals("1", rig.last("clean").text("possible_leftovers"))
    }

    // B3

    private fun loseLastAttempt() {
        rig.clerk.rotating = false // the answer that was lost brought no new device token
        rig.clerk.loses = { it.path.endsWith("attempt_first_factor") }
        assertEquals(75, rig.run("s3", once(s3()), "login"))
        rig.clerk.loses = { false }
        assertTrue(rig.clerk.sessionAlive) // signed in at T3, and nobody here knows the session
        assertNull(rig.vault("s3")["session"])
        assertNotNull(rig.vault("s3")["device token"])
    }

    @Test
    fun `the final attempt is written down before it is sent, and crossed out after a clear answer`() {
        val noted = ArrayList<String?>()
        val real = rig.clerk.handler
        rig.clerk.handler = { r -> if ("attempt_" in r.path) noted.add(rig.vault("s3")["sign-in attempt"]?.reveal()); real(r) }
        rig.run("s3", once(s3()).on("Password", "wrong-password"), "login")
        assertEquals(listOf<String?>("sent", "sent", "sent"), noted)
        assertNull(rig.vault("s3")["sign-in attempt"])
        assertEquals(0, rig.run("s3", s3(), "login"))
        assertNull(rig.vault("s3")["sign-in attempt"])
        assertNotNull(rig.vault("s3")["session"])
    }

    @Test
    fun `a sign-in whose answer was lost is found and ended by signing out`() {
        loseLastAttempt()
        val before = rig.clerk.seen.size
        val again = once(s3())
        assertEquals(75, rig.run("s3", again, "login"))
        assertEquals(before, rig.clerk.seen.size)
        assertEquals("earlier_attempt_unknown", rig.last("login").text("code"))
        assertTrue("tern s3 logout" in again.screen)
        assertEquals(0, rig.run("s3", s3(), "logout"))
        assertFalse(rig.clerk.sessionAlive)
        assertEquals("true", rig.last("logout").text("remote_session_removed"))
        assertEquals("1", rig.last("logout").text("sessions_listed"))
        assertEquals(emptyList<Path>(), rig.stored())
    }

    @Test
    fun `when the client cannot be read it is not claimed, and nothing is deleted before the user was told`() {
        loseLastAttempt()
        for (answer in listOf(Answer(503, "{}"), Answer(200, "{}"), Answer(200, """{"response":{"id":"client_1"}}"""), Answer(200, "<html>"))) {
            rig.clerk.refuseAll = answer
            assertEquals(75, rig.run("s3", s3().on("try again", "q"), "logout"))
            assertNotNull(rig.vault("s3")["device token"])
        }
        val user = s3().on("try again", "n", "no", "d")
        assertEquals(0, rig.run("s3", user, "logout"))
        assertEquals("false", rig.last("logout").text("remote_session_removed"))
        assertTrue("Please end it by hand" in user.screen && "account page, devices" in user.screen)
        assertTrue(user.screen.indexOf("Please end it by hand") < user.screen.indexOf("Removed: everything"))
    }

    @Test
    fun `a lost answer to the removal is asked again, not assumed`() {
        assertEquals(0, rig.run("s3", s3(), "login"))
        rig.clerk.rotating = false
        rig.clerk.loses = { it.path.endsWith("/remove") }
        val user = object : Terminal {
            val inner = s3()
            var asked = 0
            override fun show(text: String) = inner.show(text)
            override fun secret(prompt: String) = inner.secret(prompt)
            override fun ask(prompt: String): String {
                if ("try again" !in prompt) return inner.ask(prompt)
                if (++asked > 20) throw StopRequested()
                assertFalse(rig.clerk.sessionAlive)
                assertNotNull(rig.vault("s3")["device token"])
                rig.clerk.loses = { false }
                return ""
            }
        }
        assertEquals(0, rig.run("s3", user, "logout"))
        assertEquals("true", rig.last("logout").text("remote_session_removed"))
    }

    @Test
    fun `a device token alone is read, and each session it lists is removed`() {
        assertEquals(75, rig.run("s3", s3().on("Password", "q"), "login"))
        rig.clerk.sessions["sess_1"] = "active"
        rig.clerk.sessions["sess_2"] = "active"
        assertEquals(0, rig.run("s3", s3(), "logout"))
        assertFalse(rig.clerk.sessionAlive)
        assertEquals("2", rig.last("logout").text("sessions_listed"))
    }

    @Test
    fun `a sign-in that was sent and whose record is gone is not called removed`() {
        assertEquals(0, rig.run("s3", s3(), "login"))
        for (file in listOf("s3.bin", "s3.key")) Files.delete(rig.home.resolve(file))
        val user = s3()
        assertEquals(0, rig.run("s3", user, "logout"))
        assertEquals("false", rig.last("logout").text("remote_session_removed"))
        assertTrue("Please end it by hand" in user.screen)
    }

    @Test
    fun `signing out without ever having signed in contacts nobody`() {
        assertEquals(0, rig.run("s3", s3(), "logout"))
        assertEquals("true", rig.last("logout").text("remote_session_removed"))
        assertEquals(0, rig.requests())
    }
}
