package dev.terncode.cli.spike

import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import java.nio.file.Files
import java.nio.file.Path
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** F3, F4 and M1 to M11, in the flows. */
class ReviewFindingsTest {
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

    private fun s2() = ScriptedTerminal().on("enter. go on", "").on("How does T3 run", "1").on("offer to create", "y").on("Type yes", "yes").on("How did it go", "n")
        .on("Show the T3 Connect", "").on("^Pairing link", link())

    private fun s3() = ScriptedTerminal().on("enter. go on", "").on("How did it go", "n").on("Type yes", "yes").on("Type agree", "agree")
        .on("Email of your", rig.clerk.email).on("Which one", "2").on("Password", rig.clerk.password).on("sent to your email", rig.clerk.emailCode)

    private fun once(user: ScriptedTerminal) = user.on("enter. go on", "", "q")

    // F3

    @Test
    fun `each pairing has its own due time, and the token's age is in the result`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals(0, rig.run("s2", s2(), "routes"))
        rig.pass(40)
        assertEquals(0, rig.run("s2", s2(), "tunnel"))
        val status = ScriptedTerminal()
        rig.run("s2", status, "status")
        assertTrue("recheck pair due in 30 minutes" in status.screen && "recheck tunnel due in 70 minutes" in status.screen) { status.screen.toString() }
        assertEquals(0, rig.run("s2", s2(), "recheck"))
        assertTrue(rig.waited in 69 * 60_000L..71 * 60_000L) { "${rig.waited}" } // until 70 minutes after the second one
        val result = rig.last("recheck")
        for (slot in listOf("pair", "tunnel")) {
            assertTrue(result.text("${slot}_token_age_s").toLong() >= 4190, slot)
            assertEquals("3600", result.text("${slot}_token_lifetime_s"))
            assertEquals("true", result.text("${slot}_old_token_refused"))
            assertEquals("true", result.text("${slot}_renewed_after_expiry"))
        }
    }

    @Test
    fun `a renewal before expiry is reported as not proven, not as passed`() {
        rig.machine.lifetime = 24 * 3600
        assertEquals(0, rig.run("s2", s2(), "pair"))
        val user = once(s2())
        assertEquals(75, rig.run("s2", user, "recheck"))
        assertEquals("failed", rig.outcomes()["recheck"])
        assertEquals("true", rig.last("recheck").text("pair_renewed"))
        assertEquals("false", rig.last("recheck").text("pair_old_token_refused"))
        assertEquals("false", rig.last("recheck").text("pair_renewed_after_expiry"))
        assertTrue("not proven after expiry" in user.screen)
        assertEquals(180 * 60_000L, rig.waited) // it does not wait for a day
        assertEquals(70L, PairingBook.waitMinutes(3600))
        assertEquals(130L, PairingBook.waitMinutes(7200))
    }

    // F4

    @Test
    fun `a tailnet link has a way forward`() {
        val tailnet = "http://100.101.1.1:${rig.machine.port}/pair#token=${rig.machine.pairingCode()}"
        val no = once(s2()).on("^Pairing link", tailnet).on("if the link was made", "n")
        assertEquals(75, rig.run("s2", no, "pair"))
        assertTrue("t3 pair --tailscale" in no.screen && "make the link on this PC" in no.screen)
        assertEquals(0, rig.requests())
        assertEquals(0, rig.run("s2", s2().on("^Pairing link", tailnet), "pair"))
        assertEquals("tailnet", rig.last("pair").text("link_kind"))
        assertEquals("true", rig.last("pair").text("used_loopback_form"))
        assertTrue(rig.machine.seen.all { it.header("host")!!.startsWith("127.0.0.1") })
    }

    // M

    @Test
    fun `every option and link as an argument is refused, with the history warning, and not repeated`() {
        val secrets = listOf("http://127.0.0.1:1/pair#token=ABCDEFGH2345", "--code=ABCDEFGH2345", "t3code://pair?pairingUrl=ABCDEFGH2345", "ABCDEFGH2345")
        val words = secrets.map { listOf(it) } + secrets.map { listOf("pair", it) } + secrets.map { listOf("login", it) } + secrets.map { listOf(it, "status") } +
            listOf(listOf("--base", "ABCDEFGH2345"), listOf("--help"), listOf("-h"), listOf("pair", "--yes"), listOf("connect", "0"), listOf("connect", "1", "ABCDEFGH2345"), listOf("status", "ABCDEFGH2345"), listOf(""))
        for (spike in listOf("s2", "s3")) for (line in words) {
            val user = ScriptedTerminal()
            assertEquals(64, rig.run(spike, user, *line.toTypedArray()), "$spike $line")
            assertTrue("history" in user.screen && "HistorySavePath" in user.screen)
            assertFalse("ABCDEFGH2345" in user.screen)
        }
        assertEquals(0, rig.requests())
        assertFalse(Files.exists(rig.home))
    }

    @Test
    fun `the steps that may be named are the steps there are`() {
        for (spike in listOf("s2", "s3")) {
            val session = SpikeSession(rig.world(ScriptedTerminal()), spike, true)
            val steps = if (spike == "s2") S2Spike(session).steps else S3Spike(session, null).steps
            assertEquals(steps.map { it.id }, if (spike == "s2") S2Spike.IDS else S3Spike.IDS)
            session.close()
        }
    }

    @Test
    fun `a phone step that failed stays failed, and the run goes on`() {
        val user = s2().on("How did it go", "f").on("error code the app shows", "auth_invalid").on("Show the T3", "")
        // Every step: Enter; after a failed phone step: s.
        val wrapped = object : Terminal {
            var asked = 0
            override fun show(text: String) = user.show(text)
            override fun secret(prompt: String) = user.secret(prompt)
            override fun ask(prompt: String): String {
                if (++asked > 200) throw StopRequested()
                if ("Revoke the pairings" in user.screen && "go on" in prompt) rig.machine.revoked = true
                val failed = user.screen.substring(user.screen.lastIndexOf("=====")).contains("failed")
                return if ("s skip" in prompt && failed) "s" else user.ask(prompt)
            }
        }
        assertEquals(0, rig.run("s2", wrapped)) { user.screen.toString() }
        assertEquals("failed", rig.outcomes()["phone-pair"])
        assertEquals("failed", rig.outcomes()["phone-approval"])
        assertEquals("auth_invalid", rig.last("phone-pair").text("code"))
        assertEquals("passed", rig.outcomes()["clean"])
        assertEquals("true", rig.last("clean").text("phone_pairings_by_hand"))
    }

    @Test
    fun `leaving a failed step after a restart does not change what was recorded`() {
        assertEquals(75, rig.run("s2", once(s2().on("How did it go", "f").on("error code", "")), "phone-approval"))
        assertEquals(1, rig.run("s2", s2().on("enter. go on", "s"), "phone-approval"))
        assertEquals("failed", rig.outcomes()["phone-approval"])
        assertTrue("\"phone-approval\":\"FAILED\"" in Files.readString(rig.home.resolve("s2.state.json")))
    }

    @Test
    fun `something else at the address is a failure that can be tried again, not a block`() {
        val real = rig.machine.handler
        for (answer in listOf(Answer(200, "<html>portal</html>"), Answer(200, "{}"), Answer(404, "no"), Answer(403, "<html>"), Answer(302, "", mapOf("location" to "/login")))) {
            rig.machine.handler = { answer }
            assertEquals(75, rig.run("s2", once(s2()), "pair"))
            assertEquals("failed", rig.outcomes()["pair"], "${answer.status} ${answer.body}")
        }
        rig.machine.handler = real
        assertEquals(0, rig.run("s2", s2(), "pair"))
        rig.clerk.refuseAll = Answer(200, "<html>portal</html>")
        assertEquals(75, rig.run("s3", once(s3())))
        assertEquals("failed", rig.outcomes().getValue("methods"))
    }

    @Test
    fun `missing fields are named as missing, and the account's own list still counts`() {
        rig.clerk.environmentBody = """{"auth_config":{"native_settings":{"api_enabled":true}}}"""
        assertEquals(75, rig.run("s3", once(s3()), "methods"))
        assertEquals("failed", rig.outcomes()["methods"])
        assertEquals("incomplete_answer" to "user_settings", rig.last("methods").let { it.text("code") to it.text("reason") })
        assertEquals(0, rig.run("s3", s3(), "login"))
    }

    @Test
    fun `a locked account ends the run, and sign-in waits it out, also after a restart`() {
        rig.clerk.refuseAttempt = Answer(403, """{"errors":[{"code":"user_locked","meta":{"lockout_expires_in_seconds":1800}}]}""")
        val user = s3()
        assertEquals(75, rig.run("s3", user, "login"))
        assertEquals(1, rig.clerk.seen.count { "attempt" in it.path })
        assertTrue("has locked this account" in user.screen)
        assertEquals(1, Regex("\\[Enter. go on").findAll(user.screen).count()) // not asked whether to try again
        rig.clerk.refuseAttempt = null
        val before = rig.requests()
        rig.pass(20)
        assertEquals(75, rig.run("s3", once(s3()), "login"))
        assertEquals("wait_first", rig.last("login").text("code"))
        assertEquals(before, rig.requests())
        rig.pass(11)
        assertEquals(0, rig.run("s3", s3(), "login"))
    }

    @Test
    fun `a named waiting time is kept to, also after a restart`() {
        rig.clerk.refuseAttempt = FakeClerk.error(429, "too_many_requests", mapOf("retry-after" to "120"))
        assertEquals(75, rig.run("s3", once(s3()), "login"))
        val before = rig.requests()
        assertEquals(75, rig.run("s3", s3().on("enter. go on", "", "", "", "q"), "login"))
        assertEquals("wait_first", rig.last("login").text("code"))
        assertEquals(before, rig.requests())
        val status = ScriptedTerminal()
        rig.run("s3", status, "status")
        assertTrue("clerk: asked to wait 2 more minutes" in status.screen) { status.screen.toString() }
        rig.clerk.refuseAttempt = null
        rig.pass(3)
        assertEquals(0, rig.run("s3", s3(), "login"))
    }

    @Test
    fun `the second connection is to the first machine or none`() {
        for (step in listOf("login", "connect")) assertEquals(0, rig.run("s3", s3(), step), step)
        rig.relay.extraMachine = """{"environmentId":"env-other","label":"Other","endpoint":{"httpBaseUrl":"${rig.machine.origin}","providerKind":"cloudflare_tunnel"}}"""
        rig.relay.listed = false
        val before = rig.relay.seen.count { it.path.endsWith("/connect") }
        assertEquals(75, rig.run("s3", once(s3()), "connect-again"))
        assertEquals("same_machine_not_listed", rig.last("connect-again").text("code"))
        assertEquals(before, rig.relay.seen.count { it.path.endsWith("/connect") })
        rig.relay.listed = true
        assertEquals(0, rig.run("s3", s3(), "connect-again"))
        assertTrue(rig.last("connect-again").text("since_first_s").toLong() >= 3660)
    }

    @Test
    fun `the screens say what is true`() {
        val user = s3()
        assertEquals(0, rig.run("s3", user, "login"))
        assertEquals(0, rig.run("s3", user, "connect"))
        val text = user.screen.toString()
        for (said in listOf("You type your email: you see it, and only a salted hash of it is saved", "everything (read, write, approve devices) for one hour", "memory only")) assertTrue(said in text, said)
        assertFalse("Neither is shown" in text)
        assertTrue(rig.last("login").containsKey("email_hash"))
        // "In memory only": no machine token and no relay token is in the vault, whatever else is.
        val saved = rig.vault("s3")
        for (name in listOf("session", "device token", "proof key", "machine", "device id", "salt")) assertTrue(saved[name] != null, name)
        val keys = listOf("token", "machine token", "connect.token", "relay token")
        for (name in keys) assertNull(saved[name], name)
    }

    @Test
    fun `text from a server cannot steer the screen`() {
        val evil = "\\u001b[2J\\u202eevil\\r\\u0007"
        rig.machine.directEndpoints = """{"kind":"$evil","httpBaseUrl":"x"}"""
        rig.machine.tunnelHostname = "x.example.invalid/$evil"
        val user = once(s2())
        rig.run("s2", user, "pair")
        rig.run("s2", once(user), "routes")
        assertEquals("bad_address", rig.last("routes").text("code"))
        rig.machine.tunnelHostname = null
        val second = s2()
        assertEquals(0, rig.run("s2", second, "routes"))
        rig.relay.extraMachine = """{"environmentId":"env-2","label":"$evil","endpoint":{"httpBaseUrl":"${rig.machine.origin}","providerKind":"$evil"}}"""
        val three = s3()
        for (step in listOf("login", "machines")) assertEquals(0, rig.run("s3", three, step))
        for (screen in listOf(user.screen, second.screen, three.screen)) for (bad in listOf("\u001b", "‮", "\r")) assertFalse(bad in screen)
        assertTrue("[2Jevil" in three.screen)
    }

    @Test
    fun `anything shown is cleaned, also what is not known to come from a server`() {
        val inner = ScriptedTerminal().on("", "x")
        val terminal = ScrubbingTerminal(inner, SecretLedger())
        terminal.show("a\u001b[31mb\u009bc\nd")
        terminal.showPrivate("e\u001b]0;f")
        terminal.ask("g‮h")
        assertEquals(listOf("a[31mbc", "d", "e]0;f", "gh"), inner.screen.lines().dropLast(1))
    }

    @Test
    fun `a public address is https, a bare host, and never this PC`() {
        assertEquals("https://machine.example.invalid/".toHttpUrl(), S2Spike.publicAddress("machine.example.invalid"))
        for (bad in listOf("127.0.0.1:9", "localhost", "t3.localhost", "[::1]", "0.0.0.0", "user@x.example.invalid", "x.example.invalid/path", "x.example.invalid?q", "x.example.invalid#f", "", "a b"))
            assertNull(S2Spike.publicAddress(bad), bad)
        // Production uses that rule.
        assertNull(SpikeWorld(ScriptedTerminal(), rig.world(ScriptedTerminal()).config, rig.home, rig.evidence).tunnelAddress("127.0.0.1:${rig.machine.port}"))
    }
}
