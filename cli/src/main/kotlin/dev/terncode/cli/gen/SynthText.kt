package dev.terncode.cli.gen

import kotlin.random.Random

/** Filler text in the shapes real answers have: prose, lists, headings, code, some non-ASCII. */
class SynthText(private val random: Random) {
    fun sentence(words: Int): String = (1..words).joinToString(" ") { WORDS.random(random) }.replaceFirstChar(Char::uppercase) + "."

    fun markdown(length: Int): String {
        val out = StringBuilder()
        while (out.length < length) {
            if (out.isNotEmpty()) out.append("\n\n")
            when (random.nextInt(20)) {
                in 0..1 -> out.append("## ").append(sentence(4).dropLast(1))
                in 2..5 -> repeat(4) { out.append("- **").append(WORDS.random(random)).append("** ").append(sentence(8)).append('\n') }
                in 6..8 -> out.append(code(4 + random.nextInt(12)))
                9 -> out.append("Über die Brücke: naïve façade, 海鸥, 🐦 ").append(sentence(6))
                else -> repeat(3) { out.append(sentence(8 + random.nextInt(10))).append(' ') }
            }
        }
        return cut(out, length)
    }

    fun plain(length: Int): String {
        val out = StringBuilder()
        while (out.length < length) out.append(sentence(6 + random.nextInt(12))).append(' ')
        return cut(out, length)
    }

    fun command(length: Int): String {
        val out = StringBuilder("harbour check")
        while (out.length < length) out.append(" --").append(WORDS.random(random)).append("=\"src/").append(WORDS.random(random)).append(".ts\"")
        return cut(out, length)
    }

    fun diff(length: Int): String {
        val out = StringBuilder("@@ -1,9 +1,9 @@\n")
        while (out.length < length) out.append(" +-".random(random)).append("  const ").append(WORDS.random(random)).append(" = ").append(random.nextInt(1000)).append(";\n")
        return cut(out, length)
    }

    private fun code(lines: Int) = buildString {
        append("```ts\n")
        repeat(lines) { append("  const ").append(WORDS.random(random)).append(" = ").append(random.nextInt(1000)).append("; // ").append(WORDS.random(random)).append('\n') }
        append("```")
    }

    /** Never ends inside a surrogate pair. */
    private fun cut(text: StringBuilder, length: Int): String {
        val end = if (length < text.length && text[length - 1].isHighSurrogate()) length - 1 else minOf(length, text.length)
        return text.substring(0, end)
    }

    private companion object {
        val WORDS = ("tern flies over the harbour while a small boat drifts past quiet markers and the tide pulls weed along stone walls " +
            "near bright buoys under pale cloud before evening rain settles on wooden piers with slow steady sound").split(' ')
    }
}
