package dev.terncode.cli.spike

import dev.terncode.connect.ConnectConfig
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * S2 against the isolated server (a real T3 server, 127.0.0.1:4783 only). Runs only when `sandbox/cli/s2-codes.txt`
 * (git-ignored) holds two fresh pairing codes, one per line:
 *   pwsh -c "1..2 | % { tools\sandbox\sandbox.ps1 pair } | Set-Content sandbox\cli\s2-codes.txt"
 */
class SandboxTest {
    @TempDir lateinit var dir: Path

    @Test
    fun `pair, routes, renewal and the second pairing on a real server`() {
        val codes = Path.of(System.getProperty("tern.root"), "sandbox/cli/s2-codes.txt")
        assumeTrue(Files.exists(codes), "no pairing codes")
        val (first, second) = Files.readAllLines(codes).map { it.trim() }.filter { it.isNotEmpty() }
        Files.delete(codes)
        val links = listOf(first, second).map { "http://127.0.0.1:4783/pair#token=$it" }
        for (link in links) assertEquals(4783, link.toHttpUrl().port)
        val user = ScriptedTerminal().on("enter. go on", "").on("Type yes", "yes").on("^Pairing link", links[0], links[1])
        val world = SpikeWorld(user, ConnectConfig.packaged(), dir.resolve("home"), dir.resolve("evidence"), TestProtector)
        fun run(step: String) = SpikeRunner(world, "s2").run(listOf(step))

        assertEquals(0, run("pair")) { user.screen.toString() }
        assertEquals(0, run("routes")) { user.screen.toString() }
        val state = dir.resolve("home/s2.state.json")
        Files.writeString(state, Files.readString(state).replace(Regex("\"recheck pair\":\\d+"), "\"recheck pair\":1"))
        // Renewed at once, so the old token was not expired: reported as not proven, never as passed.
        val early = ScriptedTerminal().on("enter. go on", "", "q").on("Type yes", "yes")
        assertEquals(75, SpikeRunner(SpikeWorld(early, world.config, world.home, world.evidence, TestProtector), "s2").run(listOf("recheck")))
        assertTrue("not proven after expiry" in early.screen) { early.screen.toString() }
        assertEquals(0, run("pair")) { user.screen.toString() }
        // The used code again: the server's own refusal, named.
        val used = ScriptedTerminal().on("enter. go on", "", "q").on("Type yes", "yes").on("^Pairing link", links[0])
        assertEquals(75, SpikeRunner(SpikeWorld(used, world.config, world.home, world.evidence, TestProtector), "s2").run(listOf("pair")))
        val result = Files.walk(world.evidence).use { s -> s.filter(Files::isRegularFile).toList() }.single().let(Files::readString)
        assertTrue("invalid_credential" in result)
        assertTrue("\"pair_renewed\": true" in result && "\"pair_renewed_after_expiry\": false" in result)
        for (secret in listOf(first, second)) assertFalse(secret in result || secret in user.screen || secret in used.screen)
        assertEquals(75, SpikeRunner(SpikeWorld(stopping(), world.config, world.home, world.evidence, TestProtector), "s2").run(listOf("revoke")))
        assertEquals(true, revokeSpikeSessions() >= 2)
        assertEquals(0, run("revoke")) { user.screen.toString() }
        println(Files.walk(world.evidence).use { s -> s.filter(Files::isRegularFile).toList() }.single().let(Files::readString))
        assertEquals(0, run("clean"))
        val cleaned = Files.walk(world.evidence).use { s -> s.filter(Files::isRegularFile).toList() }.single().let(Files::readString)
        assertTrue("\"revocation_confirmed\": true" in cleaned)
    }

    private fun stopping() = ScriptedTerminal().on("enter. go on", "", "q").on("Type yes", "yes")

    /** On the isolated server only: sessions with exactly the two scopes S2 asks for. Returns how many. */
    private fun revokeSpikeSessions(): Int {
        val list = sandbox("list", "--json")
        val sessions = Json.parseToJsonElement(list.substring(list.indexOf('['), list.lastIndexOf(']') + 1)).jsonArray.map { it.jsonObject }
            .filter { it.getValue("scopes").jsonArray.map { s -> s.jsonPrimitive.content } == S2Spike.SCOPES }
        sessions.forEach { sandbox("revoke", it.text("sessionId")) }
        return sessions.size
    }

    private fun sandbox(vararg words: String): String {
        val root = Path.of(System.getProperty("tern.root"))
        val command = listOf("pwsh", "-NoProfile", "-File", root.resolve("tools/sandbox/sandbox.ps1").toString(), "cli", "auth", "session") + words + listOf("--base-dir", root.resolve("sandbox/t3home").toString())
        val builder = ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
        builder.environment().keys.removeIf { it.startsWith("T3CODE_") || it.startsWith("CLAUDE") }
        return builder.start().inputStream.readBytes().decodeToString()
    }
}
