package dev.terncode.cli.spike

import dev.terncode.connect.Secret
import java.io.Console
import java.util.Collections

/** The user asked to stop, or the window closed. Progress is on disk. */
class StopRequested : RuntimeException("stopped", null, false, false)

interface Terminal {
    fun show(text: String = "")
    fun ask(prompt: String): String

    /** Typed without echo and returned exactly as typed. Null when nothing was typed. */
    fun secret(prompt: String): Secret?

    /** Throws away whatever was typed before now. */
    fun drain() {}
}

/** The four things a real console does, so that a test can watch which of them is used. */
interface ConsoleInput {
    fun line(prompt: String): String?

    /** No echo. */
    fun hidden(prompt: String): CharArray?

    /** True when a whole line is waiting in the window's input. Lines Java has taken in already are not seen here. */
    fun pending(): Boolean
    fun print(text: String)
}

private class RealConsole(private val console: Console) : ConsoleInput {
    override fun line(prompt: String): String? = console.readLine("%s ", prompt)
    override fun hidden(prompt: String): CharArray? = console.readPassword("%s", prompt)
    override fun pending(): Boolean = runCatching { System.`in`.available() > 0 }.getOrDefault(false)
    override fun print(text: String) {
        console.writer().println(text)
        console.flush()
    }
}

/**
 * The real one. It exists only when a person's console window is attached to both input and output. Lines that were
 * typed or pasted before a prompt was shown never answer it: what waits in the window is thrown away unseen, and a
 * line that is there the moment the prompt appears was not typed by a person who read it. (Java's console keeps
 * further lines of a paste in a buffer of its own that cannot be asked, hence the second rule.)
 */
class ConsoleTerminal(
    private val console: ConsoleInput,
    private val nanos: () -> Long = System::nanoTime,
    private val settle: () -> Unit = { Thread.sleep(SETTLE_MS) },
) : Terminal {
    override fun show(text: String) = console.print(text)

    override fun ask(prompt: String): String = single { console.line(prompt) }.trim()

    override fun secret(prompt: String): Secret? = single {
        console.hidden("$prompt (nothing is shown while you type or paste) ")?.let { typed -> String(typed).also { typed.fill(' ') } }
    }.ifEmpty { null }?.let(::Secret)

    /** Read without echo: what is thrown away may be the rest of a pasted secret. */
    override fun drain() {
        while (console.pending()) (console.hidden("") ?: throw StopRequested()).fill(' ')
    }

    private fun single(read: () -> String?): String {
        while (true) {
            drain()
            val asked = nanos()
            val text = read() ?: throw StopRequested()
            if ((nanos() - asked) / 1_000_000 < EARLY_MS) continue
            settle()
            if (!console.pending()) return text
            drain()
            show("More than one line arrived. None of it was used. Type or paste one line.")
        }
    }

    companion object {
        private const val SETTLE_MS = 80L

        /** Nobody reads a question and answers it faster. */
        private const val EARLY_MS = 150L

        fun attached(): ConsoleTerminal? = System.console()?.let { ConsoleTerminal(RealConsole(it)) }
    }
}

/** Every secret of this run, so that outputs can be checked against it. Lives in memory only. */
class SecretLedger {
    private val values = Collections.synchronizedSet(LinkedHashSet<String>())

    fun add(secret: Secret) {
        values.add(secret.reveal())
        values.add(secret.reveal().trim())
    }

    /** For the screen. Very short values (a one-time code) are included: hiding too much is harmless here. */
    fun scrub(text: String): String = known(4).fold(text) { out, value -> out.replace(value, "[removed]") }

    /** For files. Short digit codes are left out, because they match timings by accident; no code path writes them. */
    fun leaksIn(text: String): Boolean = known(8).any { it in text }

    private fun known(minimum: Int) = synchronized(values) { values.filter { it.length >= minimum }.sortedByDescending { it.length } }
}

/** Text from a server cannot move the cursor, change colours, reorder letters or start lines of its own. */
object ScreenText {
    private val UNSEEN = setOf("Cf", "Zl", "Zp", "Cs", "Co")

    fun clean(text: String): String = text.filter { it == '\n' || !it.isISOControl() && it.category.code !in UNSEEN }

    /** One short line. */
    fun label(text: String): String = clean(text).replace("\n", "").take(60)
}

class ScrubbingTerminal(private val inner: Terminal, private val ledger: SecretLedger) : Terminal {
    override fun show(text: String) = inner.show(ScreenText.clean(ledger.scrub(text)))
    override fun ask(prompt: String) = inner.ask(ScreenText.clean(ledger.scrub(prompt)))
    override fun secret(prompt: String) = inner.secret(ScreenText.clean(ledger.scrub(prompt)))?.also { if (!Prompts.isWord(it.reveal())) ledger.add(it) }
    override fun drain() = inner.drain()

    /** For the user's own addresses, which the ledger hides everywhere else. */
    fun showPrivate(text: String) = inner.show(ScreenText.clean(text))

    fun bell() = inner.show("\u0007")
}
