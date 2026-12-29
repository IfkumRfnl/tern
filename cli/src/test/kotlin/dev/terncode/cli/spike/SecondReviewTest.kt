package dev.terncode.cli.spike

import dev.terncode.cli.RpcSocket
import dev.terncode.cli.SocketOptions
import dev.terncode.cli.WireTap
import dev.terncode.cli.shutdown
import dev.terncode.connect.Secret
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeMachine
import dev.terncode.connect.fake.MiniServer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.AclEntry
import java.nio.file.attribute.AclFileAttributeView
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir

/** Second review, 3, 4 and 6 to 11. */
class SecondReviewTest {
    @TempDir lateinit var dir: Path
    private lateinit var rig: Rig

    @BeforeEach
    fun start() {
        rig = Rig(dir)
        rig.machine.tunnelHostname = "127.0.0.1:${rig.machine.port}"
    }

    @AfterEach
    fun stop() = rig.close()

    private fun link(machine: FakeMachine = rig.machine) = "${machine.origin}/pair#token=${machine.pairingCode()}"

    private fun s2() = ScriptedTerminal().on("enter. go on", "").on("Type yes", "yes").on("^Pairing link", link())

    private fun s3() = ScriptedTerminal().on("enter. go on", "").on("How did it go", "n").on("Type yes", "yes").on("Type agree", "agree")
        .on("Email of your", rig.clerk.email).on("Which one", "2").on("Password", rig.clerk.password)

    private fun once(user: ScriptedTerminal) = user.on("enter. go on", "", "q")

    private fun renewals() = rig.machine.seen.count { it.path == "/oauth/token" && it.form["subject_token_type"] == "urn:ietf:params:oauth:token-type:access_token" }

    private fun pairBoth() = listOf("pair", "routes", "tunnel").forEach { assertEquals(0, rig.run("s2", s2(), it), it) }

    // 3

    @Test
    fun `a retry of the re-check runs only the slot that failed, at once`() {
        pairBoth()
        rig.pass(71)
        val real = rig.machine.handler
        var renewed = 0
        rig.machine.handler = { r -> if (r.path == "/oauth/token" && ++renewed == 2) Answer(502, "{}") else real(r) }
        assertEquals(75, rig.run("s2", once(s2()), "recheck"))
        assertEquals("true", rig.last("recheck").text("pair_renewed_after_expiry"))
        assertFalse("tunnel_renewed_after_expiry" in rig.last("recheck"))
        assertEquals(2, renewals())
        val again = s2()
        assertEquals(0, rig.run("s2", again, "recheck"))
        assertEquals(3, renewals())
        assertEquals(0L, rig.waited)
        assertFalse("pair_renewed" in rig.last("recheck"))
        for (slot in listOf("pair", "tunnel")) assertEquals("true", rig.last("recheck").text("${slot}_renewed_after_expiry"), slot)
        // Both are proven: a third time sends nothing at all.
        val before = rig.requests()
        assertEquals(0, rig.run("s2", s2(), "recheck"))
        assertEquals(before, rig.requests())
        assertEquals(0L, rig.waited)
    }

    @Test
    fun `the first slot failing does not keep the second from being proven`() {
        pairBoth()
        rig.pass(71)
        val real = rig.machine.handler
        var renewed = 0
        rig.machine.handler = { r -> if (r.path == "/oauth/token" && ++renewed == 1) Answer(502, "{}") else real(r) }
        assertEquals(75, rig.run("s2", once(s2()), "recheck"))
        assertEquals("true", rig.last("recheck").text("tunnel_renewed_after_expiry"))
        assertEquals(0, rig.run("s2", s2(), "recheck"))
        assertEquals(3, renewals())
        assertEquals(0L, rig.waited)
    }

    @Test
    fun `what was renewed after expiry is not renewed or waited for again because the inbox failed`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        rig.pass(71)
        val real = rig.machine.handler
        for (broken in listOf("/ws", "/api/auth/websocket-ticket/rpc")) {
            rig.machine.handler = { r -> if (r.path == broken) Answer(503, "{}") else real(r) }
            assertEquals(75, rig.run("s2", once(s2()), "recheck"))
            assertEquals("failed", rig.outcomes()["recheck"])
        }
        rig.machine.handler = real
        assertEquals(0, rig.run("s2", s2(), "recheck"))
        assertEquals(1, renewals())
        assertEquals(0L, rig.waited)
        assertEquals("true", rig.last("recheck").text("pair_renewed_after_expiry"))
    }

    @Test
    fun `no second wait starts without a word`() {
        rig.machine.lifetime = 24 * 3600
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals(75, rig.run("s2", once(s2()), "recheck"))
        val waited = rig.waited
        val renewals = renewals()
        for (answer in listOf("", "q")) {
            val user = once(s2()).on("Type w to wait", answer)
            assertEquals(75, rig.run("s2", user, "recheck"))
            assertTrue("expires in about 180 minutes" in user.screen) { user.screen.toString() }
            assertEquals(waited to renewals, rig.waited to renewals())
        }
        assertEquals(75, rig.run("s2", once(s2()).on("Type w to wait", "w"), "recheck"))
        assertEquals(waited + 180 * 60_000, rig.waited)
    }

    // 4

    @Test
    fun `status reads, and does nothing else`() {
        for (spike in listOf("s2", "s3")) {
            assertEquals(0, rig.run(spike, ScriptedTerminal(), "status"))
            assertFalse(Files.exists(rig.home))
        }
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals(0, rig.run("s3", s3(), "login"))
        for (spike in listOf("s2", "s3")) {
            Files.writeString(rig.home.resolve("$spike.state.json"), "{")
            val before = rig.stored().associate { it.toString() to Files.readAllBytes(it).toList() }
            val user = ScriptedTerminal().on("", "delete")
            assertEquals(1, rig.run(spike, user, "status"))
            assertTrue(user.visible.isEmpty() && user.hidden.isEmpty())
            assertEquals(before, rig.stored().associate { it.toString() to Files.readAllBytes(it).toList() })
        }
    }

    // 6

    @Test
    @EnabledOnOs(OS.WINDOWS)
    fun `files that cannot be looked at are not taken for files that are not there`() {
        val home = Files.createDirectories(dir.resolve("locked"))
        Vault(home, "s3", TestProtector) { error("not expected") }["x"] = Secret("value")
        val state = home.resolve("s3.state.json")
        SpikeState(state, home.resolve("s3.state.tmp")) { 0 }.save()
        val paths = listOf(home.resolve("s3.bin"), state, home)
        val views = paths.map { Files.getFileAttributeView(it, AclFileAttributeView::class.java) }
        val before: List<List<AclEntry>> = views.map { it.acl }
        try {
            views.forEach { it.acl = emptyList() }
            assertFalse(Files.exists(state) || Files.notExists(state), "the case this is about")
            assertThrows(VaultUnreadable::class.java) { SpikeState(state, home.resolve("s3.state.tmp")) { 0 } }
            assertThrows(VaultUnreadable::class.java) { Vault(home, "s3", TestProtector) { error("not expected") }["x"] }
            assertThrows(VaultUnreadable::class.java) { Vault(home, "s3", TestProtector) { error("not expected") }["y"] = Secret("other") }
        } finally {
            views.zip(before).reversed().forEach { (view, acl) -> view.acl = acl }
        }
        assertEquals(Secret("value"), Vault(home, "s3", TestProtector) { error("not expected") }["x"])
    }

    // 7

    @Test
    fun `machine entries that cannot be used are counted, and the good one is connected to`() {
        assertEquals(0, rig.run("s3", s3(), "login"))
        rig.relay.extraMachine = """{"environmentId":"env-2","label":"Old PC"},{"environmentId":"env-3","endpoint":{"httpBaseUrl":"http://192.168.1.5:1"}}"""
        assertEquals(0, rig.run("s3", s3(), "machines"))
        assertEquals("1" to "2", rig.last("machines").let { it.text("machines") to it.text("unusable_machines") })
        val user = s3()
        assertEquals(0, rig.run("s3", user, "connect"))
        assertTrue("2 of the entries cannot be used" in user.screen)
        rig.relay.listed = false
        assertEquals(75, rig.run("s3", once(s3()), "connect"))
        assertEquals("failed" to "no_machines", rig.last("connect").let { it.text("outcome") to it.text("code") })
    }

    // 8

    @Test
    fun `nothing a server says on the socket is printed`() {
        val words = "words-of-the-server"
        rig.machine.unasked = listOf("""{"_tag":"$words"}""", """{"_tag":"Defect","defect":"$words"}""")
        val user = s2()
        assertEquals(0, rig.run("s2", user, "pair"))
        rig.machine.unasked = listOf("$words is no JSON")
        val broken = once(s2())
        assertEquals(75, rig.run("s2", broken, "pair"))
        for (text in listOf(rig.console.toString(), user.screen.toString(), broken.screen.toString(), rig.resultText())) assertFalse(words in text) { text }
        MiniServer().use { server ->
            server.handler = { Answer(403, words) }
            val http = OkHttpClient()
            val socket = RpcSocket(http, "${server.origin}/ws".toHttpUrl(), SocketOptions(), WireTap { _, _ -> }).open()
            val closed = runBlocking { withTimeout(10_000) { socket.closed.await() } }
            assertTrue(words in closed.detail)
            assertEquals("socket closed: 403", closed.message)
            http.shutdown()
        }
    }

    // 9

    @Test
    fun `one machine that asks to wait does not hold another, and no address is in the progress file`() {
        val real = rig.machine.handler
        rig.machine.handler = { Answer(429, "{}", mapOf("retry-after" to "600")) }
        assertEquals(75, rig.run("s2", once(s2()), "pair"))
        rig.machine.handler = real
        val seen = rig.machine.seen.size
        assertEquals(75, rig.run("s2", once(s2()), "pair"))
        assertEquals("wait_first", rig.last("pair").text("code"))
        assertEquals(seen, rig.machine.seen.size)
        val state = Files.readString(rig.home.resolve("s2.state.json"))
        for (address in listOf("127.0.0.1", "${rig.machine.port}")) assertFalse(address in state.substringAfter("\"hold\"").substringBefore('}'), address)
        assertTrue(SpikeState.holdKey(rig.machine.origin.toHttpUrl()) in state)
        val status = ScriptedTerminal()
        rig.run("s2", status, "status")
        assertTrue("a machine: asked to wait 10 more minutes" in status.screen) { status.screen.toString() }
        FakeMachine().use { other ->
            assertNotEquals(SpikeState.holdKey(rig.machine.origin.toHttpUrl()), SpikeState.holdKey(other.origin.toHttpUrl()))
            assertEquals(0, rig.run("s2", s2().on("^Pairing link", link(other)), "pair"))
        }
    }

    // 10

    @Test
    fun `cleaning up is offered again although it is noted as done`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        assertEquals(0, rig.run("s3", s3(), "login"))
        for ((spike, ids) in listOf("s2" to S2Spike.IDS, "s3" to S3Spike.IDS)) for (noted in listOf("PASSED", "SKIPPED", "BLOCKED")) {
            val file = rig.home.resolve("$spike.state.json")
            val text = Files.readString(file)
            // As after a run whose last step was noted and whose files could not be removed.
            val outcomes = ids.joinToString(",", "\"outcomes\":{", "}") { "\"$it\":\"$noted\"" }
            val left = ids.joinToString(",", "\"left\":[", "]") { "\"$it\"" }
            Files.writeString(file, text.replace(Regex("\"outcomes\":\\{[^}]*\\}"), outcomes).replace(Regex("\"left\":\\[[^]]*\\]"), left))
            val user = s2().on("enter. go on", "q")
            assertEquals(75, rig.run(spike, user), "$spike $noted")
            assertTrue((if (spike == "s2") "Remove everything" else "Sign out and remove everything") in user.screen || noted == "SKIPPED" && spike == "s3") { "$spike $noted ${user.screen}" }
        }
        val file = rig.home.resolve("s3.state.json")
        Files.writeString(file, Files.readString(file).replace("SKIPPED", "PASSED").replace("BLOCKED", "PASSED"))
        assertEquals(0, rig.run("s3", s3()))
        assertFalse(rig.clerk.sessionAlive)
    }

    // 11

    @Test
    fun `a login left with s ends the run there, says what to do, and is asked again next time`() {
        val skip = s3().on("enter. go on", "", "s")
        assertEquals(75, rig.run("s3", skip)) { skip.screen.toString() }
        assertTrue("run stops here" in skip.screen && "tern s3 logout" in skip.screen && "tern s3  again" in skip.screen)
        assertFalse("not_signed_in" in skip.screen || "Get a token" in skip.screen)
        assertEquals(mapOf("methods" to "passed", "login" to "skipped"), rig.outcomes())
        // The same for one that failed and is then left.
        val failed = s3().on("Password", "wrong-password").on("enter. go on", "", "s")
        assertEquals(75, rig.run("s3", failed)) { failed.screen.toString() }
        assertEquals("failed", rig.outcomes()["login"])
        assertTrue("run stops here" in failed.screen)
        assertEquals(setOf("methods", "login"), rig.outcomes().keys)
        assertEquals(0, rig.run("s3", s3()))
        assertEquals("passed", rig.outcomes()["connect-again"])
    }
}
