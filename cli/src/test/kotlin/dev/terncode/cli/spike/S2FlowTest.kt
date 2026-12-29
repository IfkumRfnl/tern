package dev.terncode.cli.spike

import dev.terncode.connect.fake.Answer
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class S2FlowTest {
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

    private fun user() = ScriptedTerminal()
        .on("enter. go on", "").on("How does T3 run", "1").on("offer to create", "y").on("Type yes", "yes").on("How did it go", "n").on("Show the T3 Connect", "")
        .on("^Pairing link", link(), link())

    /** The user revokes when the revoke screen is up. */
    private fun revoking(inner: ScriptedTerminal) = object : Terminal {
        override fun show(text: String) = inner.show(text)
        override fun secret(prompt: String) = inner.secret(prompt)
        override fun ask(prompt: String): String {
            if ("Revoke the pairings" in inner.screen && "go on" in prompt) rig.machine.revoked = true
            return inner.ask(prompt)
        }
    }

    @Test
    fun `the whole run`() {
        val user = user()
        assertEquals(0, rig.run("s2", revoking(user))) { user.screen.toString() }
        for (step in listOf("host", "pair", "routes", "tunnel", "recheck", "revoke", "clean")) assertEquals("passed", rig.outcomes()[step], step)
        for (step in listOf("phone-pair", "phone-approval", "phone-tailscale", "phone-again")) assertEquals("skipped", rig.outcomes()[step], step)
        assertEquals("desktop_app", rig.last("host").text("t3_runs_as"))
        assertEquals("3", rig.last("pair").text("threads"))
        assertEquals("loopback", rig.last("pair").text("link_kind"))
        assertEquals("true", rig.last("pair").text("renewal_offered"))
        assertEquals("""["lan","tailnet"]""", rig.last("routes").getValue("direct_kinds").toString())
        assertEquals("true", rig.last("routes").text("connect_address"))
        assertEquals("true", rig.last("recheck").text("pair_renewed"))
        assertEquals("true", rig.last("recheck").text("tunnel_renewed"))
        assertEquals("true", rig.last("revoke").text("pair_revoked"))
        assertTrue(rig.waited in 69 * 60_000L..71 * 60_000L) { "${rig.waited}" }
        assertEquals(emptyList<Path>(), rig.stored())
        assertTrue(rig.relay.seen.isEmpty() && rig.clerk.seen.isEmpty())
    }

    @Test
    fun `only reading is asked for, with a proof, under Tern Code's name`() {
        rig.run("s2", user(), "pair")
        val exchange = rig.machine.seen.single { it.path == "/oauth/token" }
        assertEquals("orchestration:read relay:read", exchange.form["scope"])
        assertEquals("Tern Code (unofficial) · spike on PC", exchange.form["client_label"])
        assertTrue(exchange.header("dpop") != null)
    }

    @Test
    fun `no secret, address or title reaches the screen, the output or the files`() {
        val user = user()
        var proven = false
        rig.onSleep = {
            if (!proven) rig.stored().forEach { rig.assertNoSecretIn(it.fileName.toString(), String(Files.readAllBytes(it), Charsets.ISO_8859_1)) }
            proven = true
        }
        rig.run("s2", revoking(user))
        assertTrue(proven)
        rig.assertNoSecretIn("the screen", user.screen.toString())
        rig.assertNoSecretIn("the result file", rig.resultText())
        rig.assertNoSecretIn("the process output", rig.console.toString())
        for (private in listOf("127.0.0.1", "192.168.77.5", "ts.net", "Synthetic PC", rig.machine.id, "Private title", "${rig.machine.port}")) assertFalse(private in rig.resultText(), private)
    }

    @Test
    fun `a plain http LAN link is used inside this PC only, and only if the user says so`() {
        val lan = "http://192.168.77.5:${rig.machine.port}/pair#token=${rig.machine.pairingCode()}"
        assertEquals(75, rig.run("s2", user().on("^Pairing link", lan).on("if the link was made", "n").on("enter. go on", "", "q"), "pair"))
        assertEquals("pending", rig.outcomes()["pair"])
        assertTrue(rig.machine.seen.isEmpty())
        assertEquals(0, rig.run("s2", user().on("^Pairing link", lan), "pair"))
        assertEquals("true", rig.last("pair").text("used_loopback_form"))
        assertEquals("lan", rig.last("pair").text("link_kind"))
    }

    @Test
    fun `plain http to anywhere else, and things that are no link, are refused and can be typed again`() {
        for (bad in listOf("http://example.invalid/pair#token=ABCDEFGHJKLM", "hello", "https://x.example.invalid/pair")) {
            val user = user().on("^Pairing link", bad).on("enter. go on", "", "q")
            assertEquals(75, rig.run("s2", user, "pair"))
            assertEquals("bad_pairing_link", rig.last("pair").text("code"), bad)
            assertFalse("ABCDEFGHJKLM" in user.screen)
        }
        assertTrue(rig.machine.seen.isEmpty())
    }

    @Test
    fun `nothing is contacted without yes`() {
        assertEquals(75, rig.run("s2", user().on("Type yes", "yes", "no", "q"), "pair")) // the spike, but not this address
        assertTrue(rig.machine.seen.isEmpty())
        assertEquals(75, rig.run("s2", user().on("Type yes", "y"), "pair"))
        assertTrue(rig.machine.seen.isEmpty())
    }

    @Test
    fun `a used code is named, not repeated`() {
        val used = link()
        assertEquals(0, rig.run("s2", user().on("^Pairing link", used), "pair"))
        assertEquals(75, rig.run("s2", user().on("^Pairing link", used).on("enter. go on", "", "q"), "pair"))
        assertEquals("invalid_credential", rig.last("pair").text("reason"))
        assertEquals(2, rig.machine.count("/oauth/token"))
    }

    @Test
    fun `a link of another machine is not redeemed`() {
        assertEquals(0, rig.run("s2", user(), "pair"))
        rig.machine.reportedId = "env-other"
        assertEquals(75, rig.run("s2", user().on("enter. go on", "", "q"), "pair"))
        assertEquals("other_machine", rig.last("pair").text("code"))
        assertEquals(1, rig.machine.count("/oauth/token"))
    }

    @Test
    fun `a tunnel that refuses does not end the other checks`() {
        val user = user()
        val real = rig.machine.handler
        rig.machine.handler = { r -> if ("Pair at the T3 Connect address" in user.screen && r.path == "/.well-known/t3/environment" && "Connect again" !in user.screen) Answer(403, "<html>", mapOf("cf-ray" to "1")) else real(r) }
        assertEquals(0, rig.run("s2", revoking(user))) { user.screen.toString() }
        assertEquals("blocked", rig.outcomes()["tunnel"])
        assertEquals("passed", rig.outcomes()["recheck"])
        assertEquals("passed", rig.outcomes()["clean"])
    }

    @Test
    fun `an expired token renews after a restart, in a new process`() {
        rig.run("s2", user(), "pair")
        rig.pass(80)
        assertEquals(0, rig.run("s2", user(), "recheck"))
        assertEquals(0L, rig.waited)
        assertEquals("true", rig.last("recheck").text("pair_renewed"))
        assertEquals("true", rig.last("recheck").text("pair_renewed_after_expiry"))
    }

    @Test
    fun `revocation is checked, a clock problem does not count as revoked`() {
        rig.run("s2", user(), "pair")
        assertEquals(75, rig.run("s2", user().on("enter. go on", "", "q"), "revoke"))
        assertEquals("false", rig.last("revoke").text("pair_revoked"))
        val real = rig.machine.handler
        rig.machine.handler = { Answer(401, """{"code":"auth_invalid","reason":"invalid_credential","dpopFailureReason":"time_window"}""") }
        assertEquals(75, rig.run("s2", user().on("enter. go on", "", "q"), "revoke"))
        assertEquals("time_window", rig.last("revoke").text("reason"))
        rig.machine.handler = real
        rig.machine.revoked = true
        assertEquals(0, rig.run("s2", user(), "revoke"))
        assertEquals("true", rig.last("revoke").text("pair_revoked"))
    }

    @Test
    fun `cleaning without revoking says what is left`() {
        rig.run("s2", user(), "pair")
        val user = user()
        assertEquals(0, rig.run("s2", user, "clean"))
        assertEquals("false", rig.last("clean").text("revocation_confirmed"))
        assertTrue("Not confirmed as revoked" in user.screen)
        assertEquals(emptyList<Path>(), rig.stored())
    }

    @Test
    fun `a pairing link as an argument is refused`() {
        assertEquals(64, rig.run("s2", user(), "pair", link()))
        assertTrue(rig.machine.seen.isEmpty())
    }
}
