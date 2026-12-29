package dev.terncode.cli.spike

import dev.terncode.connect.Secret

/**
 * Every question the spikes ask. One rule for all: `q` stops, a listed answer counts, anything else is asked again.
 * No other word is ever taken for consent, and no word that means "no" is ever sent anywhere.
 */
class Prompts(private val terminal: Terminal) {
    /** Enter or `y` goes on. Returns "" for that, or the [other] letter that was typed. */
    fun goOn(prompt: String, vararg other: String): String = until(prompt, "Press Enter to go on, or one of the letters shown. q stops.") { answer ->
        if (answer == "" || answer == "y") "" else answer.takeIf { it in other }
    }

    /** Only the whole [word] counts; Enter does not. */
    fun agree(prompt: String, word: String) {
        until(prompt, "Only \"$word\" goes on. q stops.") { answer -> answer.takeIf { it == word } }
    }

    /** One of [options]. Enter only where "" is one of them. */
    fun choice(prompt: String, vararg options: String): String =
        until(prompt, "Please type one of: ${options.joinToString { it.ifEmpty { "Enter" } }}. q stops.") { answer -> answer.takeIf { it in options } }

    /** Null when left out with Enter. */
    fun number(prompt: String): Long? = until(prompt, "A whole number, or Enter to leave it out. q stops.") { answer ->
        if (answer.isEmpty()) LEFT_OUT else answer.toLongOrNull()?.takeIf { it in 0..10_000_000 }
    }.takeIf { it != LEFT_OUT }

    fun index(prompt: String, size: Int): Int =
        until(prompt, "A number from 1 to $size. q stops.") { answer -> answer.toIntOrNull()?.takeIf { it in 1..size } } - 1

    /** An error code as the app shows it; null when left out. */
    fun code(prompt: String): String? = until(prompt, "Letters, digits and _ only, or Enter if there is none. q stops.") { answer ->
        answer.takeIf { it.isEmpty() || it.matches(Regex("[a-z][a-z0-9_]{2,63}")) && !isWord(it) }
    }.ifEmpty { null }

    /** Typed visibly. Enter stops. */
    fun email(prompt: String): String {
        while (true) {
            val typed = terminal.ask(prompt)
            if (typed.isEmpty() || typed.lowercase() == "q") throw StopRequested()
            if (typed.matches(Regex("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))) return typed
            terminal.show("That is not an email address; it was not sent. q stops.")
        }
    }

    /** Typed without echo. Enter or a lone q stops and is never submitted. */
    fun secret(prompt: String, kind: SecretKind): Secret {
        while (true) {
            val typed = terminal.secret(prompt)?.reveal() ?: throw StopRequested()
            if (typed.trim().lowercase() == "q") throw StopRequested()
            val value = if (kind == SecretKind.PASSWORD) typed else typed.filterNot(Char::isWhitespace)
            if (!isWord(typed) && kind.accepts(value)) return Secret(value)
            terminal.show("That does not look like ${kind.what}; it was not used or sent. Enter or q stops.")
        }
    }

    private fun <T : Any> until(prompt: String, hint: String, read: (String) -> T?): T {
        while (true) {
            val answer = terminal.ask(prompt).trim().lowercase()
            if (answer == "q") throw StopRequested()
            read(answer)?.let { return it }
            terminal.show(hint)
        }
    }

    enum class SecretKind(val what: String, private val shape: Regex) {
        PASSWORD("a password", Regex(".+")),
        DIGITS("a code of digits", Regex("[0-9]{4,10}")),
        BACKUP("a backup code", Regex("[A-Za-z0-9-]{6,40}")),
        LINK("a link", Regex("[!-~]{4,2000}"));

        fun accepts(value: String) = shape.matches(value)
    }

    companion object {
        private const val LEFT_OUT = -1L
        private val WORDS = setOf("q", "n", "no", "quit", "stop", "exit", "cancel", "abort", "y", "yes", "s", "skip")

        fun isWord(text: String) = text.trim().lowercase() in WORDS
    }
}
