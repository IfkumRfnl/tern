package dev.terncode.cli.spike

import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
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

/** What counts as proof that a sign-in ended, and the way out when something is broken. Second review, 2 and 5. */
class LogoutProofTest {
    @TempDir lateinit var dir: Path
    private lateinit var rig: Rig

    @BeforeEach
    fun start() { rig = Rig(dir) }

    @AfterEach
    fun stop() = rig.close()

    private fun user() = ScriptedTerminal().on("enter. go on", "").on("Type yes", "yes").on("Type agree", "agree")
        .on("Email of your", rig.clerk.email).on("Which one", "2").on("Password", rig.clerk.password)

    private fun loseLastAttempt(rotated: Boolean) {
        // createClient, start, then the attempt: its answer is the one that brings the next device token.
        rig.clerk.rotating = rotated
        rig.clerk.loses = { it.path.endsWith("attempt_first_factor") }
        assertEquals(75, rig.run("s3", user().on("enter. go on", "", "q"), "login"))
        rig.clerk.loses = { false }
        rig.clerk.rotating = false
        assertTrue(rig.clerk.sessionAlive)
        assertNotNull(rig.vault("s3")["sign-in attempt"])
    }

    /** Not removed, said so before anything went, and what was stored stayed as it was until `d`. */
    private fun assertNotProven(why: String) {
        val held = rig.vault("s3")["device token"]
        val stopped = user().on("try again", "q")
        assertEquals(75, rig.run("s3", stopped, "logout"), why)
        assertEquals("false", rig.last("logout").text("remote_session_removed"), why)
        assertTrue("Please end it by hand" in stopped.screen && "account page, devices" in stopped.screen, why)
        assertEquals(held, rig.vault("s3")["device token"], why)
        val again = user().on("try again", "", "q")
        assertEquals(75, rig.run("s3", again, "logout"), why)
        assertEquals(held, rig.vault("s3")["device token"], why)
        val last = user().on("try again", "d")
        assertEquals(0, rig.run("s3", last, "logout"), why)
        assertEquals("false", rig.last("logout").text("remote_session_removed"), why)
        assertEquals("skipped", rig.last("logout").text("outcome"), why)
        assertEquals(emptyList<Path>(), rig.stored(), why)
    }

    private fun fresh() {
        rig.close()
        rig = Rig(Files.createTempDirectory(dir, "run"))
    }

    @Test
    fun `the client is known before the answer that may sign in is sent`() {
        val known = ArrayList<String?>()
        for (along in listOf(true, false)) {
            fresh()
            rig.clerk.sendsClient = along
            val real = rig.clerk.handler
            rig.clerk.handler = { r -> if ("attempt_" in r.path) known.add(rig.vault("s3")["client"]?.reveal()); real(r) }
            assertEquals(0, rig.run("s3", user(), "login"))
        }
        assertEquals(listOf<String?>("client_1", "client_1"), known)
        // A stored device token that ended: Clerk makes another client for the sign-in and does not say so.
        fresh()
        rig.clerk.sendsClient = false
        assertEquals(75, rig.run("s3", user().on("Password", "q"), "login"))
        rig.clerk.forgetDevices()
        assertEquals(0, rig.run("s3", user(), "login"))
        assertEquals("client_2", rig.vault("s3")["client"]!!.reveal())
        assertEquals(0, rig.run("s3", user(), "logout"))
        assertFalse(rig.clerk.sessionAlive)
    }

    @Test
    fun `a lost attempt whose device token ended is not proven gone by no client or a fresh one`() {
        for (stale in FakeClerk.Stale.entries) {
            fresh()
            loseLastAttempt(rotated = true)
            rig.clerk.stale = stale
            assertNotProven("$stale")
            assertTrue(rig.clerk.sessionAlive)
        }
    }

    @Test
    fun `a lost attempt with nothing listed is not proven gone, also by the same client`() {
        loseLastAttempt(rotated = false)
        rig.clerk.sessions.clear()
        assertNotProven("nothing listed")
        assertEquals("lost_attempt_not_listed", rig.steps().last { it.text("step") == "logout" }.text("code"))
    }

    @Test
    fun `a known session is not proven gone by what a fresh client does not have`() {
        for (stale in FakeClerk.Stale.entries) {
            fresh()
            assertEquals(0, rig.run("s3", user(), "login"))
            rig.clerk.forgetDevices()
            rig.clerk.stale = stale
            rig.clerk.rotating = false
            assertNotProven("$stale")
            assertTrue(rig.clerk.sessionAlive)
        }
    }

    @Test
    fun `a missing or fresh client does not prove anything without a lost attempt either`() {
        for (stale in listOf(FakeClerk.Stale.NULL, FakeClerk.Stale.FRESH)) {
            fresh()
            assertEquals(75, rig.run("s3", user().on("Password", "q"), "login"))
            assertNull(rig.vault("s3")["sign-in attempt"])
            rig.clerk.forgetDevices()
            rig.clerk.stale = stale
            assertNotProven("$stale")
        }
    }

    @Test
    fun `a 404 proves nothing while the client could not be read`() {
        assertEquals(0, rig.run("s3", user(), "login"))
        rig.clerk.rotating = false
        val real = rig.clerk.handler
        rig.clerk.handler = { r ->
            if (r.path == "/v1/client") Answer(503, "{}") else if (r.path.endsWith("/remove")) FakeClerk.error(404, "resource_not_found") else real(r)
        }
        assertNotProven("404")
    }

    @Test
    fun `the same client proves it, and its new device tokens are taken`() {
        assertEquals(0, rig.run("s3", user(), "login"))
        for (n in 2..6) rig.clerk.sessions["sess_$n"] = "active"
        val user = user()
        assertEquals(0, rig.run("s3", user, "logout")) { user.screen.toString() }
        assertEquals("true" to "6", rig.last("logout").let { it.text("remote_session_removed") to it.text("sessions_listed") })
        assertFalse(rig.clerk.sessionAlive)
        assertTrue(rig.clerk.seen.takeLast(7).map { it.header("authorization") }.distinct().size >= 3)
    }

    @Test
    fun `a vault that cannot be written does not keep anybody from signing out`() {
        assertEquals(0, rig.run("s3", user(), "login"))
        Files.createDirectories(rig.home.resolve("s3.tmp/x"))
        Files.createDirectories(rig.home.resolve("s3.state.tmp/x"))
        val user = user()
        assertEquals(1, rig.run("s3", user, "logout")) // the blocking folders are named as not removed
        assertEquals("true", rig.last("logout").text("remote_session_removed"))
        assertFalse(rig.clerk.sessionAlive)
        assertTrue("only in this window" in user.screen) { user.screen.toString() }
        assertFalse(Files.exists(rig.home.resolve("s3.bin")) || Files.exists(rig.home.resolve("s3.key")))
    }

    @Test
    fun `a vault that cannot be written and a service that cannot be reached still leave d`() {
        assertEquals(0, rig.run("s3", user(), "login"))
        Files.createDirectories(rig.home.resolve("s3.tmp/x"))
        Files.createDirectories(rig.home.resolve("s3.state.tmp/x"))
        for (answer in listOf(Answer(503, "{}"), FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "30", "authorization" to "other")))) {
            rig.clerk.refuseAll = answer
            val stopped = user().on("try again", "q")
            assertEquals(75, rig.run("s3", stopped, "logout"))
            assertTrue("Please end it by hand" in stopped.screen)
            assertTrue(Files.exists(rig.home.resolve("s3.bin")))
        }
        val user = user().on("try again", "", "d")
        assertEquals(1, rig.run("s3", user, "logout"))
        assertEquals("false", rig.last("logout").text("remote_session_removed"))
        assertFalse(Files.exists(rig.home.resolve("s3.bin")))
    }

    @Test
    fun `a class that does not load while signing out leads to the manual steps`() {
        assertEquals(0, rig.run("s3", user(), "login"))
        rig.clerk.rotating = false
        rig.onNow = { if (Throwable().stackTrace.any { it.className.endsWith("ServerClock") }) throw NoClassDefFoundError("dev/terncode/Gone") }
        val inside = user().on("try again", "", "q")
        assertEquals(75, rig.run("s3", inside, "logout"))
        assertEquals("noclassdeffounderror", rig.last("logout").text("reason"))
        assertTrue("Please end it by hand" in inside.screen && "account page, devices" in inside.screen)
        assertTrue(Files.exists(rig.home.resolve("s3.bin")))
        rig.onNow = {}
        assertEquals(0, rig.run("s3", user(), "logout"))
        assertFalse(rig.clerk.sessionAlive)
    }

    @Test
    fun `a class that does not load before that, or in the other spike, does too`() {
        for ((spike, step, named) in listOf(Triple("s3", "logout", "account page, devices"), Triple("s2", "clean", "Sharing & access"))) {
            val link = "${rig.machine.origin}/pair#token=${rig.machine.pairingCode()}"
            assertEquals(0, rig.run(spike, user().on("^Pairing link", link), if (spike == "s3") "login" else "pair"))
            val good = rig.protector
            rig.protector = object : KeyProtector by good {
                override fun unprotect(data: ByteArray): ByteArray = throw NoClassDefFoundError("dev/terncode/Gone")
            }
            val broken = user().on("enter. go on", "", "q")
            assertEquals(75, rig.run(spike, broken, step)) { broken.screen.toString() }
            assertTrue(named in broken.screen && "Nothing was deleted" in broken.screen) { broken.screen.toString() }
            if (spike == "s3") assertEquals("false", rig.last("logout").text("remote_session_removed"))
            assertTrue(Files.exists(rig.home.resolve("$spike.bin")))
            rig.protector = good
        }
    }

    @Test
    fun `a problem outside the steps names what to end by hand`() {
        for ((spike, named) in listOf("s3" to "account page, devices", "s2" to "Sharing & access")) {
            val user = user()
            val broken = object : Terminal by user {
                override fun ask(prompt: String): String = throw NoClassDefFoundError("dev/terncode/Gone")
            }
            assertEquals(1, rig.run(spike, broken))
            assertTrue("Stopped by an internal problem" in user.screen && named in user.screen) { user.screen.toString() }
        }
    }

    @Test
    fun `signing out speaks of T3 Connect only if it was used`() {
        assertEquals(0, rig.run("s3", user(), "login"))
        val without = user()
        assertEquals(0, rig.run("s3", without, "logout"))
        assertFalse("T3 Connect" in without.screen || "approvals" in without.screen) { without.screen.toString() }
        assertTrue("Account page, devices" in without.screen)
        for (step in listOf("login", "connect")) assertEquals(0, rig.run("s3", user(), step))
        val with = user()
        assertEquals(0, rig.run("s3", with, "logout"))
        assertTrue("\"T3 Connect\" entry" in with.screen && "connect-device revoke" in with.screen)
        // The same in the list for ending it by hand.
        assertEquals(0, rig.run("s3", user(), "login"))
        rig.clerk.refuseAll = Answer(503, "{}")
        val hand = user().on("try again", "d")
        assertEquals(0, rig.run("s3", hand, "logout"))
        assertFalse("T3 Connect" in hand.screen) { hand.screen.toString() }
    }
}
