package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.json.JsonScanException

/**
 * Whether a value that is passed on unread is JSON that can be read later: by the screen that shows it, and by the cache
 * that writes it out again. Anything else is refused here, where it costs one value, and not there. Nesting is bounded: those
 * readers are recursive.
 */
internal class RawCheck(private val s: String) {
    private var open = NONE

    /** Where the value that begins at [start] ends. */
    fun end(start: Int): Int {
        var depth = 0
        var i = start
        while (true) {
            i = space(i)
            val c = at(i)
            if (c == '{' || c == '[') {
                if (depth == MAX_DEPTH) fail("nested too deep", i)
                if (depth == open.size) open = open.copyOf(minOf(maxOf(16, depth * 2), MAX_DEPTH))
                open[depth] = c.code.toByte()
                i = space(i + 1)
                if (at(i) != closing(c)) {
                    depth++
                    i = if (c == '{') key(i) else i
                    continue
                }
                i++
            } else i = scalar(i, c)
            // A value has ended: so may those around it.
            while (true) {
                if (depth == 0) return i
                i = space(i)
                val around = open[depth - 1].toInt().toChar()
                if (at(i) == ',') {
                    i = space(i + 1)
                    if (around == '{') i = key(i)
                    break
                }
                if (at(i) != closing(around)) fail("expected ',' or a bracket", i)
                depth--
                i++
            }
        }
    }

    private fun closing(open: Char) = if (open == '{') '}' else ']'

    private fun at(i: Int): Char = if (i < s.length) s[i] else fail("end of text", i)

    private fun fail(what: String, i: Int): Nothing = throw JsonScanException("$what at $i")

    private fun space(from: Int): Int {
        var i = from
        while (i < s.length && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        return i
    }

    /** A name and its colon. */
    private fun key(from: Int): Int {
        if (at(from) != '"') fail("expected a key", from)
        val end = space(string(from))
        if (at(end) != ':') fail("expected ':'", end)
        return end + 1
    }

    private fun scalar(i: Int, c: Char): Int = when (c) {
        '"' -> string(i)
        't' -> word(i, "true")
        'f' -> word(i, "false")
        'n' -> word(i, "null")
        else -> number(i)
    }

    private fun word(i: Int, word: String): Int = if (s.startsWith(word, i)) i + word.length else fail("expected $word", i)

    private fun string(start: Int): Int {
        var i = start + 1
        while (true) {
            val c = at(i)
            when {
                c == '"' -> return i + 1
                c < ' ' -> fail("control character", i)
                c != '\\' -> i++
                at(i + 1) == 'u' -> i = unicode(i + 2)
                at(i + 1) in "\"\\/bfnrt" -> i += 2
                else -> fail("unknown escape", i)
            }
        }
    }

    private fun unicode(start: Int): Int {
        for (i in start until start + 4) if (at(i) !in '0'..'9' && at(i) !in 'a'..'f' && at(i) !in 'A'..'F') fail("bad unicode escape", i)
        return start + 4
    }

    private fun number(start: Int): Int {
        var i = if (at(start) == '-') start + 1 else start
        i = if (at(i) == '0') i + 1 else digits(i)
        if (i < s.length && s[i] == '.') i = digits(i + 1)
        if (i < s.length && (s[i] == 'e' || s[i] == 'E')) i = digits(if (at(i + 1) == '+' || at(i + 1) == '-') i + 2 else i + 1)
        return i
    }

    private fun digits(start: Int): Int {
        var i = start
        while (i < s.length && s[i] in '0'..'9') i++
        return if (i == start) fail("expected a digit", i) else i
    }

    private companion object {
        /** T3's own values are a few levels deep. */
        const val MAX_DEPTH = 200
        val NONE = ByteArray(0)
    }
}
