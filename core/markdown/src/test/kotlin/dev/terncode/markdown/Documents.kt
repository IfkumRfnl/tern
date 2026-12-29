package dev.terncode.markdown

import kotlin.random.Random

/** Made-up messages: sensible ones for timings, and ones put together to be awkward for the restart logic. */
internal class Documents(private val random: Random) {
    private val words = ("apply events locally parse off the main thread never resend under a new id the window is bounded " +
        "so a long thread opens like a short one cache tail block fence row cursor snapshot replay").split(' ')

    fun sentence(count: Int = 4 + random.nextInt(14)): String = (1..count).joinToString(" ") { words.random(random) }

    /** Prose as a model writes it. */
    fun prose(): String {
        val out = StringBuilder()
        repeat(1 + random.nextInt(4)) {
            if (it > 0) out.append(' ')
            out.append(sentence())
            when (random.nextInt(8)) {
                0 -> out.append(" **").append(sentence(2)).append("**")
                1 -> out.append(" `").append(words.random(random)).append("()`")
                2 -> out.append(" [").append(sentence(2)).append("](https://example.com/").append(words.random(random)).append(")")
                3 -> out.append(" *").append(sentence(1)).append("*")
            }
            out.append('.')
        }
        return out.toString()
    }

    /** A sensible message of about [length] characters. */
    fun message(length: Int): String {
        val out = StringBuilder()
        while (out.length < length) {
            when (random.nextInt(10)) {
                0 -> out.append("## ").append(sentence(4)).append("\n\n")
                1, 2 -> repeat(3 + random.nextInt(5)) { out.append("- ").append(prose()).append('\n') }.also { out.append('\n') }
                3 -> repeat(3 + random.nextInt(3)) { out.append(it + 1).append(". ").append(prose()).append('\n') }.also { out.append('\n') }
                4, 5 -> {
                    out.append("```kotlin\n")
                    repeat(5 + random.nextInt(60)) { out.append("    val ${words.random(random)} = ${words.random(random)}(${random.nextInt(100)}) // ${words.random(random)}\n") }
                    out.append("```\n\n")
                }
                6 -> {
                    out.append("| a | b | c |\n| --- | :-: | --: |\n")
                    repeat(2 + random.nextInt(8)) { out.append("| ${words.random(random)} | `${words.random(random)}` | ${random.nextInt(1000)} |\n") }
                    out.append('\n')
                }
                7 -> out.append("> ").append(prose()).append("\n\n")
                else -> out.append(prose()).append("\n\n")
            }
        }
        return out.toString()
    }

    /** Pieces that open, close, interrupt and reinterpret each other, at every depth, with every kind of line end. */
    fun awkward(pieces: Int = 2 + random.nextInt(14)): String {
        val out = StringBuilder()
        if (random.nextInt(20) == 0) out.append('\uFEFF')
        repeat(pieces) {
            out.append(prefix()).append(FRAGMENTS.random(random))
            out.append(LINE_ENDS.random(random))
        }
        if (random.nextBoolean()) out.append(FRAGMENTS.random(random))
        return out.toString()
    }

    private var indent = ""

    private fun prefix(): String {
        when (random.nextInt(7)) {
            0 -> indent += PREFIXES.random(random)
            1 -> indent = ""
            2 -> indent = indent.dropLast(1 + random.nextInt(3))
            3 -> indent = indent.map { if (it == '>') it else ' ' }.joinToString("")
        }
        if (indent.length > 14) indent = ""
        return indent
    }

    companion object {
        private val LINE_ENDS = listOf("\n", "\n", "\n", "\n\n", "\n\n", "\r\n", "\r\n\r\n", "\r", "", "\n>\n", "\n \n", "\n\t\n")
        private val PREFIXES = listOf("> ", ">", "- ", "* ", "+ ", "1. ", "7) ", "10. ", "  ", "    ", "\t", "   ", "-\t", " - ", "- [ ] ", "2.  ")
        private val FRAGMENTS = listOf(
            "a", "text with **bold** and *it* and `code`", "**", "*a", "_b_", "~~gone~~", "~one~", "`", "``", "a `b\nc` d",
            "```", "```kotlin", "``` x", "~~~", "~~~~ js", "````", "```mermaid", "```math\nx^2\n```", "code();", "    code();",
            "# h", "## h ##", "#", "#nope", "===", "---", "***", "- - -", "--", "=", "_ _ _", "# ",
            "- a", "- ", "-", "* b", "+ c", "1. d", "1) e", "2. f", "9. g", "- [ ] t", "- [x] t", "- [x]", "[ ] t", "1. [X] u", "1234567890. n",
            "> q", ">", "> > r", ">> s", ">- t", "> ```", "> | a | b |\n> |---|---|", "lazy",
            "| a | b |", "|---|---|", "| :-- | --: |", "| 1 | 2 |", "|", "a | b", "--- | ---", "| x \\| y | `z|w` |", "||", "| a |\n|---|\n| 1 |", "|-", "|:-:|",
            "[foo]", "[foo]: /one", "[foo]: /two \"t\"", "[FOO][]", "[x][foo]", "[bar]", "[bar]:", "[bar]: <b c>", "/late", "\"title\"", "\"title", "title\"", "[a]: /a\n[b]: /b", "![foo]", "[l](u \"t\")", "[l](", "](u)", "[", "]", "![i](p.png)", "![j](q.png) ![k](r.png)",
            "<div>", "</div>", "<!-- c", "-->", "<b>x</b>", "<pre>", "</pre>", "<a href=\"x\">", "<", "<?php", "?>",
            "https://example.com/x", "www.example.com", "a@b.example", "<https://a.example>", "&amp; &copy; &#0;", "\\", "\\*", "a  ", "b\\",
            "$$", "\$\$x\$\$", "$$\na\n$$", "\$skill and model:a/b.", "C:\\a\\.b\\_c", "\uD83D\uDE00", "\uD83D", "\uDE00", "\u202E rtl \u2066x\u2069", "\u0000", "\u00A0", "\u2028", "\t", "  ", "",
            "x\n".repeat(90), "```\n" + "l\n".repeat(85) + "```", "| a |\n|---|\n" + "| r |\n".repeat(85), "- n\n".repeat(12), "> ```\n" + "> z\n".repeat(50),
        )
    }
}
