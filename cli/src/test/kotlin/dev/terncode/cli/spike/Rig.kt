package dev.terncode.cli.spike

import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.Secret
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.FakeMachine
import dev.terncode.connect.fake.FakeRelay
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertFalse

/** Answers prompts by rule, the first that matches; records everything shown. An unexpected prompt stops the run. */
class ScriptedTerminal : Terminal {
    private class Rule(val prompt: Regex, val answers: ArrayDeque<String>, val forever: Boolean)

    private val rules = ArrayList<Rule>()
    val screen = StringBuilder()
    private var prompts = 0

    /** What was typed where it shows, and what was typed where it does not. */
    val visible = ArrayList<String>()
    val hidden = ArrayList<String>()
    var drains = 0

    /** With one answer the rule holds for good; with several, each is used once. */
    fun on(prompt: String, vararg answers: String) = apply {
        rules.add(0, Rule(Regex(prompt, RegexOption.IGNORE_CASE), ArrayDeque(answers.toList()), answers.size == 1))
    }

    override fun show(text: String) { screen.appendLine(text) }

    override fun ask(prompt: String): String = answer(prompt).also(visible::add)

    private fun answer(prompt: String): String {
        screen.appendLine(prompt)
        // A step that keeps failing would otherwise be tried for ever.
        if (++prompts > 200) throw StopRequested()
        val rule = rules.firstOrNull { it.prompt.containsMatchIn(prompt) && it.answers.isNotEmpty() } ?: throw StopRequested()
        return if (rule.forever) rule.answers.first() else rule.answers.removeFirst()
    }

    override fun secret(prompt: String): Secret? = answer(prompt).also(hidden::add).ifEmpty { null }?.let(::Secret)

    override fun drain() { drains++ }
}

/** Stands in for DPAPI where its half second per call would add up. */
object TestProtector : KeyProtector {
    override val name = "test"
    override fun protect(key: ByteArray) = ByteArray(key.size) { (key[it].toInt() xor 0x5a).toByte() }
    override fun unprotect(data: ByteArray) = protect(data)
}

/** Fakes on loopback, a clock that waiting moves forward, and folders that are thrown away. */
class Rig(private val dir: Path) : AutoCloseable {
    val clerk = FakeClerk()
    val machine = FakeMachine()
    val relay = FakeRelay(clerk, machine)
    var millis = System.currentTimeMillis()
    var waited = 0L
    var onSleep: () -> Unit = {}
    var onNow: () -> Unit = {}
    val home: Path = dir.resolve("local/TernCode/spike")
    val evidence: Path = dir.resolve("evidence")
    val console = ByteArrayOutputStream()
    var protector: KeyProtector = TestProtector

    fun world(terminal: Terminal) = SpikeWorld(terminal, ConnectConfig(clerk.publishableKey, "t3-relay", relay.origin), home, evidence, protector, { onNow(); millis }, ::sleep, ::loopbackTunnel)

    /** The production rule refuses this PC, so the fake machine's "public" address is let through here only. */
    private fun loopbackTunnel(host: String) = if (host == "127.0.0.1:${machine.port}") machine.origin.toHttpUrl() else S2Spike.publicAddress(host)

    fun vault(spike: String) = Vault(home, spike, protector) { error("not expected") }

    fun requests() = clerk.seen.size + relay.seen.size + machine.seen.size

    /** Time passes for this PC and for every server. */
    fun pass(minutes: Long) {
        millis += minutes * 60_000
        offset()
    }

    private fun sleep(ms: Long) {
        onSleep()
        // A wait that never ends would otherwise run for ever on this clock.
        if (waited > 24 * 3_600_000L) throw StopRequested()
        millis += ms
        waited += ms
        offset()
    }

    private fun offset() {
        val seconds = (millis - System.currentTimeMillis()) / 1000
        for (server in listOf(clerk, relay, machine)) server.clockOffsetSeconds = seconds
    }

    /** Runs a spike with the process's own output captured as well. */
    fun run(spike: String, terminal: Terminal, vararg words: String): Int {
        val (out, err) = System.out to System.err
        val capture = PrintStream(console, true)
        System.setOut(capture)
        System.setErr(capture)
        try {
            return SpikeRunner(world(terminal), spike).run(words.toList())
        } finally {
            System.setOut(out)
            System.setErr(err)
        }
    }

    fun resultText(): String = files(evidence).joinToString("\n") { Files.readString(it) }

    fun steps(): List<JsonObject> = files(evidence).flatMap { Json.parseToJsonElement(Files.readString(it)).jsonObject.getValue("steps").jsonArray.map { s -> s.jsonObject } }

    fun last(step: String): JsonObject = steps().last { it.text("step") == step }

    fun outcomes(): Map<String, String> = steps().associate { it.text("step") to it.text("outcome") }

    fun stored(): List<Path> = files(home).filterNot { it.fileName.toString().endsWith(".lock") }

    /** Everything that must not be anywhere. */
    fun secrets(): List<String> = clerk.issued + relay.issued + machine.issued + listOf(clerk.email, clerk.password, clerk.totp, clerk.emailCode, "synthetic.person", "Private title", "user_synthetic", "sess_1")

    fun assertNoSecretIn(what: String, text: String) {
        for (secret in secrets()) assertFalse(secret in text) { "$what holds ${secret.take(12)}" }
    }

    override fun close() { clerk.close(); relay.close(); machine.close() }

    private fun files(root: Path): List<Path> = if (!Files.exists(root)) emptyList() else Files.walk(root).use { s -> s.filter(Files::isRegularFile).toList() }
}

fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content
