package dev.terncode.cli.spike

import dev.terncode.cli.spike.Prompts.SecretKind
import dev.terncode.connect.Secret
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.condition.EnabledIfSystemProperty

/** No word but the listed answer goes on, at any prompt; nothing typed early or pasted too long answers one. */
// The slow tier (tasks/README.md): runs only with `-Pslow`.
@EnabledIfSystemProperty(named = "tern.slow", matches = "true")
class PromptTest {
    @TempDir lateinit var dir: Path
    private lateinit var rig: Rig

    @BeforeEach
    fun start() { rig = Rig(dir) }

    @AfterEach
    fun stop() = rig.close()

    private val words = listOf("no", "n", "quit", "stop", "q", "N", "Q", "abort", "yess", "ye")

    /** Answers the first prompt that matches with [word] and, when asked again, with q. Notes what had happened until then. */
    private inner class Doubting(private val inner: ScriptedTerminal, pattern: String, private val word: String, private val after: String = "") : Terminal {
        private val pattern = Regex(pattern, RegexOption.IGNORE_CASE)
        private var asked = 0
        var requests = -1
        var passed = -1

        override fun show(text: String) = inner.show(text)
        override fun ask(prompt: String) = doubt(prompt) ?: inner.ask(prompt)
        override fun secret(prompt: String): Secret? = doubt(prompt)?.let(::Secret) ?: inner.secret(prompt)
        override fun drain() = inner.drain()

        private fun doubt(prompt: String): String? {
            if ("Revoke the pairings" in inner.screen) rig.machine.revoked = true
            if (!pattern.containsMatchIn(prompt) || after !in inner.screen) return null
            if (++asked > 50) throw StopRequested()
            if (requests >= 0) return "q"
            requests = rig.requests()
            passed = passed()
            return word
        }

        fun passed() = if (rig.resultText().isEmpty()) 0 else rig.steps().count { it.text("outcome") == "passed" }
    }

    private fun doubted(spike: String, make: () -> ScriptedTerminal, pattern: String, word: String, after: String = "", vararg steps: String) {
        rig.close()
        rig = Rig(Files.createTempDirectory(dir, "run"))
        rig.machine.tunnelHostname = "127.0.0.1:${rig.machine.port}"
        rig.clerk.secondFactors = listOf("totp")
        rig.clerk.afterFirst = "needs_second_factor"
        val user = Doubting(make(), pattern, word, after)
        assertEquals(75, rig.run(spike, user, *steps), "$pattern $word")
        assertTrue(user.requests >= 0, "never asked: $pattern")
        assertEquals(user.requests, rig.requests(), "$pattern $word")
        assertEquals(user.passed, user.passed(), "$pattern $word")
    }

    private fun link() = "${rig.machine.origin}/pair#token=${rig.machine.pairingCode()}"

    private fun s2() = ScriptedTerminal().on("enter. go on", "").on("How does T3 run", "1").on("offer to create", "y").on("Type yes", "yes").on("How did it go", "w")
        .on("Show the T3 Connect", "").on("a number from the app", "").on("^Pairing link", link(), link())

    private fun s3() = ScriptedTerminal().on("enter. go on", "").on("How did it go", "w").on("a number from the app", "").on("Type yes", "yes").on("Type agree", "agree")
        .on("Email of your", rig.clerk.email).on("Which one", "2").on("Password", rig.clerk.password).on("authenticator", rig.clerk.totp)

    @Test
    fun `S2, every prompt, every word that is not an answer`() {
        for (word in words) {
            for (pattern in listOf("enter. go on", "Type yes", "^Pairing link", "How does T3 run", "Show the T3 Connect", "a number from the app")) doubted("s2", ::s2, pattern, word)
            // At the address, after the first yes.
            doubted("s2", ::s2, "Type yes", word, "This will contact")
            // "n" is an answer to these two, and does not go on with anything.
            if (word.lowercase() != "n") for (pattern in listOf("offer to create", "How did it go")) doubted("s2", ::s2, pattern, word)
            for (after in listOf("Which ways lead", "Connect again after", "Revoke the pairings", "Remove everything")) doubted("s2", ::s2, "enter. go on", word, after)
        }
    }

    @Test
    fun `S3, every prompt, every word that is not an answer`() {
        for (word in words) {
            for (pattern in listOf("enter. go on", "Type yes", "Type agree", "Email of your", "Which one", "authenticator", "a number from the app")) doubted("s3", ::s3, pattern, word)
            // "yess" and "ye" could be someone's password; every word that means no could not.
            if (word !in setOf("yess", "ye")) doubted("s3", ::s3, "Password", word)
            doubted("s3", ::s3, "Type yes", word, "This will contact")
            if (word.lowercase() != "n") doubted("s3", ::s3, "How did it go", word)
            for (after in listOf("Get a token", "Connect again after", "Sign out and remove")) doubted("s3", ::s3, "enter. go on", word, after)
        }
    }

    @Test
    fun `an empty answer at a secret prompt stops and sends nothing`() {
        for ((pattern, spike) in listOf("Password" to "s3", "authenticator" to "s3", "^Pairing link" to "s2")) {
            rig.close()
            rig = Rig(Files.createTempDirectory(dir, "run"))
            rig.clerk.secondFactors = listOf("totp")
            rig.clerk.afterFirst = "needs_second_factor"
            val inner = if (spike == "s3") s3() else s2()
            assertEquals(75, rig.run(spike, inner.on(pattern, "")))
            assertEquals(1, inner.hidden.count { it.isEmpty() })
            val attempts = rig.clerk.seen.count { "attempt" in it.path }
            assertEquals(if (pattern == "authenticator") 1 else 0, attempts)
            assertEquals(0, rig.machine.count("/oauth/token"))
        }
    }

    @Test
    fun `s is not offered where cleaning up is the work, and does nothing there`() {
        assertEquals(0, rig.run("s2", s2(), "pair"))
        for (word in listOf("s", "skip", "d", "n")) {
            val user = s2().on("enter. go on", word, "q")
            assertEquals(75, rig.run("s2", user, "clean"))
            assertFalse("s skip" in user.screen)
            assertTrue(rig.stored().isNotEmpty())
            assertFalse("clean" in rig.outcomes())
        }
        assertEquals(0, rig.run("s2", s2().on("enter. go on", "y"), "clean"))
        assertEquals(emptyList<Path>(), rig.stored())
    }

    @Test
    fun `the welcome says what the prompts do`() {
        val user = ScriptedTerminal().on("enter. go on", "q")
        rig.run("s2", user)
        for (text in listOf("Enter or y goes on", "s skips a step where it is offered", "q stops", "Anything else is asked again")) assertTrue(text in user.screen, text)
    }

    @Test
    fun `each kind of prompt takes its answers and asks again for everything else`() {
        fun prompts(vararg answers: String) = Prompts(ScriptedTerminal().on("p", *answers, "q"))
        for (word in words.filter { it.lowercase() != "q" }) {
            assertThrows(StopRequested::class.java, { prompts(word).goOn("p", "s") }, word)
            assertThrows(StopRequested::class.java, { prompts(word).agree("p", "yes") }, word)
            assertThrows(StopRequested::class.java, { prompts(word).number("p") }, word)
            assertThrows(StopRequested::class.java, { prompts(word).index("p", 3) }, word)
            assertThrows(StopRequested::class.java, { prompts(word).email("p") }, word)
            for (kind in listOf(SecretKind.DIGITS, SecretKind.BACKUP)) assertThrows(StopRequested::class.java, { prompts(word).secret("p", kind) }, word)
        }
        for (word in listOf("no", "n", "quit", "stop", " q ", "Q", "cancel")) for (kind in SecretKind.entries) assertThrows(StopRequested::class.java, { prompts(word).secret("p", kind) }, word)
        for (word in listOf("no", "n", "quit", "stop")) assertThrows(StopRequested::class.java, { prompts(word).code("p") }, word)
        assertThrows(StopRequested::class.java) { prompts("", "y").agree("p", "yes") }
        assertThrows(StopRequested::class.java) { prompts("0", "4", "").index("p", 3) }
        assertThrows(StopRequested::class.java) { Prompts(ScriptedTerminal().on("p", "")).email("p") }
        assertEquals("", prompts("yes", "").goOn("p"))
        assertEquals("", prompts("Y").goOn("p"))
        assertEquals("s", prompts("x", "s").goOn("p", "s"))
        assertNull(prompts("").number("p"))
        assertEquals(12L, prompts("-1", "12").number("p"))
        assertEquals("invalid_credential", prompts("a b", "invalid_credential").code("p"))
    }

    @Test
    fun `q stops at once, at every kind of prompt`() {
        val kinds = listOf<Prompts.() -> Unit>({ goOn("p", "s") }, { agree("p", "yes") }, { choice("p", "a") }, { number("p") }, { index("p", 3) }, { code("p") }, { email("p") }) +
            SecretKind.entries.map { kind -> { secret("p", kind) } }
        for ((i, ask) in kinds.withIndex()) for (q in listOf("q", "Q", " q ".takeIf { i >= 7 } ?: "q")) {
            val terminal = ScriptedTerminal().on("p", q)
            assertThrows(StopRequested::class.java) { Prompts(terminal).ask() }
            assertEquals(1, terminal.visible.size + terminal.hidden.size, "$i $q")
        }
    }

    @Test
    fun `a password is taken exactly as typed, a code without its spaces`() {
        fun typed(text: String, kind: SecretKind) = Prompts(ScriptedTerminal().on("p", text)).secret("p", kind).reveal()
        assertEquals("  two spaces, then one ", typed("  two spaces, then one ", SecretKind.PASSWORD))
        assertEquals("123456", typed(" 123 456 ", SecretKind.DIGITS))
        rig.clerk.password = " spaced password "
        assertEquals(0, rig.run("s3", s3().on("Password", " spaced password "), "login"))
    }

    @Test
    fun `secrets are typed at hidden prompts only`() {
        rig.clerk.secondFactors = listOf("totp")
        rig.clerk.afterFirst = "needs_second_factor"
        val user = s3()
        assertEquals(0, rig.run("s3", user, "login"))
        assertEquals(listOf(rig.clerk.password, rig.clerk.totp), user.hidden)
        val code = s3().on("Which one", "1").on("sent to your email", rig.clerk.emailCode)
        assertEquals(0, rig.run("s3", user, "logout"))
        assertEquals(0, rig.run("s3", code, "login"))
        assertEquals(listOf(rig.clerk.emailCode, rig.clerk.totp), code.hidden)
        val pairing = s2()
        assertEquals(0, rig.run("s2", pairing, "pair"))
        assertTrue(pairing.hidden.single().contains("#token="))
        for (secret in listOf(rig.clerk.password, rig.clerk.totp, rig.clerk.emailCode, pairing.hidden.single())) assertFalse(secret in user.visible + code.visible + pairing.visible)
    }

    private class FakeConsole(vararg lines: String) : ConsoleInput {
        /** In the window's input, and in Java's own buffer, which [pending] cannot see. */
        val waiting = ArrayDeque<String>()
        val buffered = ArrayDeque<String>()
        var clock = 0L
        val later = ArrayDeque(lines.toList())
        val shown = ArrayList<String>()
        val echoed = ArrayList<String>()

        private var reads = 0

        private fun next(): String? = if (++reads > 50) null else buffered.removeFirstOrNull() ?: waiting.removeFirstOrNull() ?: later.removeFirstOrNull()?.let { typed ->
            clock += 1_000_000_000
            val parts = typed.split("\n")
            waiting.addAll(parts.drop(1))
            parts.first()
        }

        override fun line(prompt: String): String? = next()?.also(echoed::add)
        override fun hidden(prompt: String): CharArray? = next()?.toCharArray()
        override fun pending() = waiting.isNotEmpty()
        override fun print(text: String) { shown.add(text) }
    }

    private fun terminal(console: FakeConsole) = ConsoleTerminal(console, { console.clock }) {}

    @Test
    fun `lines of a paste that Java took in with the first one answer nothing`() {
        // Seen in a real window: with a paste of three lines the second and third come back at once from the next reads.
        val console = FakeConsole("the answer")
        console.buffered.addAll(listOf("yes", "", "y"))
        assertEquals("the answer", terminal(console).ask("Type yes"))
        val hidden = FakeConsole("a-password")
        hidden.buffered.addAll(listOf("second-line", "q"))
        assertEquals("a-password", terminal(hidden).secret("p")!!.reveal())
        assertTrue(hidden.echoed.isEmpty())
    }

    @Test
    fun `a paste whose further lines still wait is not used at all, and not shown`() {
        val console = FakeConsole("pasted-secret-1\npasted-secret-2\n", "the-one-line")
        val terminal = terminal(console)
        assertEquals("the-one-line", terminal.secret("p")!!.reveal())
        assertTrue(console.echoed.isEmpty())
        assertTrue(console.shown.any { "More than one line" in it } && console.shown.none { "pasted" in it })
        val visible = FakeConsole("yes\n\n\n", "q")
        assertEquals("q", terminal(visible).ask("Type yes"))
    }

    @Test
    fun `what was typed before a prompt does not answer it, and is not shown`() {
        val console = FakeConsole("typed-now")
        console.waiting.addAll(listOf("", "y", "yes"))
        assertEquals("typed-now", terminal(console).ask("[Enter] go on"))
        assertEquals(listOf("typed-now"), console.echoed)
        console.waiting.addAll(listOf("", "early"))
        terminal(console).drain()
        assertFalse(console.pending())
    }

    @Test
    fun `a secret is read without echo and as it is, and a closed window stops`() {
        val console = FakeConsole(" spaced ", "")
        val terminal = terminal(console)
        assertEquals(" spaced ", terminal.secret("p")!!.reveal())
        assertNull(terminal.secret("p"))
        assertTrue(console.echoed.isEmpty())
        assertThrows(StopRequested::class.java) { terminal.ask("p") }
    }

    @Test
    fun `input typed during a wait is thrown away`() {
        val user = s2()
        assertEquals(0, rig.run("s2", user, "pair"))
        val before = user.drains
        assertEquals(0, rig.run("s2", user, "recheck")) { user.screen.toString() }
        assertTrue(user.drains > before)
    }
}
