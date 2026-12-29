package dev.terncode.protocol.decode.direct

import dev.terncode.protocol.json.IdTableException
import dev.terncode.protocol.json.JsonScanException
import dev.terncode.protocol.model.RawJson

/**
 * Reads JSON text front to back without a tree, without descriptors and without a string per key. Not thread safe.
 * [ids] is the response's id table, or null when ids are written out.
 */
internal class JsonReader(val s: String, private val ids: Array<String>? = null, from: Int = 0) {
    var at = from
        private set

    /** The first backslash at or after the text read last: strings before it have no escapes. One pass over the text in all. */
    private var backslash = -1

    private var open = ByteArray(32)

    fun fail(what: String): Nothing = throw JsonScanException("$what at $at")

    /** The next character that is not space. */
    fun peek(): Char {
        while (at < s.length) {
            val c = s[at]
            if (c > ' ') return c
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') fail("control character")
            at++
        }
        fail("end of text")
    }

    private fun take(c: Char) {
        if (peek() != c) fail("expected '$c'")
        at++
    }

    /** Nothing but space may follow. */
    fun end() {
        while (at < s.length) if (s[at++] > ' ') fail("text after the value")
    }

    /** Calls [field] with the [Keys] number of each member; it must read the member's value. */
    inline fun members(field: (key: Int) -> Unit) {
        if (!firstMember()) return
        do field(key()) while (moreMembers())
    }

    fun firstMember(): Boolean {
        take('{')
        if (peek() != '}') return true
        at++
        return false
    }

    fun moreMembers(): Boolean {
        when (peek()) {
            ',' -> { at++; return true }
            '}' -> { at++; return false }
            else -> fail("expected ',' or '}'")
        }
    }

    inline fun elements(element: () -> Unit) {
        if (!firstElement()) return
        do element() while (moreElements())
    }

    fun firstElement(): Boolean {
        take('[')
        if (peek() != ']') return true
        at++
        return false
    }

    fun moreElements(): Boolean {
        when (peek()) {
            ',' -> { at++; return true }
            ']' -> { at++; return false }
            else -> fail("expected ',' or ']'")
        }
    }

    fun key(): Int {
        if (peek() != '"') fail("expected a key")
        val start = at + 1
        var i = start
        var hash = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '"') break
            if (c == '\\') { skipString(); take(':'); return Keys.UNKNOWN }
            hash = hash * 31 + c.code
            i++
        }
        if (i >= s.length) fail("unterminated key")
        at = i + 1
        take(':')
        return Keys.find(s, start, i, hash)
    }

    /** Reads a `null` if there is one. */
    fun isNull(): Boolean {
        if (peek() != 'n') return false
        word("null")
        return true
    }

    private fun word(word: String) {
        if (!s.startsWith(word, at)) fail("expected $word")
        at += word.length
        if (at < s.length && s[at].isLetterOrDigit()) fail("expected $word")
    }

    fun stringOrNull(): String? = if (isNull()) null else string()

    fun string(): String {
        if (peek() != '"') fail("expected a string")
        val start = at + 1
        val quote = s.indexOf('"', start)
        if (quote < 0) fail("unterminated string")
        if (backslash < start) findBackslash(start)
        if (backslash < quote) return escaped(start, quote)
        at = quote + 1
        return s.substring(start, quote)
    }

    private fun findBackslash(from: Int) {
        val found = s.indexOf('\\', from)
        backslash = if (found < 0) Int.MAX_VALUE else found
    }

    private fun escaped(start: Int, firstQuote: Int): String {
        val out = StringBuilder(firstQuote - start)
        var from = start
        var quote = firstQuote
        while (true) {
            // Looked for again only after an escaped quote: text with many line ends is passed over once, not once per line.
            if (quote < from) quote = s.indexOf('"', from)
            if (quote < 0) fail("unterminated string")
            if (backslash < from) findBackslash(from)
            if (quote < backslash) {
                at = quote + 1
                return out.append(s, from, quote).toString()
            }
            out.append(s, from, backslash)
            from = escape(backslash + 1, out)
        }
    }

    /** Reads what follows a backslash and returns where the text goes on. */
    private fun escape(i: Int, out: StringBuilder): Int {
        if (i >= s.length) fail("unterminated escape")
        out.append(
            when (val c = s[i]) {
                '"', '\\', '/' -> c
                'n' -> '\n'
                't' -> '\t'
                'r' -> '\r'
                'b' -> '\b'
                'f' -> '\u000C'
                'u' -> return unicode(i + 1, out)
                else -> fail("unknown escape")
            },
        )
        return i + 1
    }

    private fun unicode(i: Int, out: StringBuilder): Int {
        if (i + 4 > s.length) fail("unterminated escape")
        var code = 0
        for (k in i until i + 4) {
            val digit = if (s[k] < '\u0080') Character.digit(s[k], 16) else -1
            if (digit < 0) fail("bad unicode escape")
            code = code * 16 + digit
        }
        out.append(code.toChar())
        return i + 4
    }

    fun idOrNull(): String? = when (val c = peek()) {
        '"' -> string()
        'n' -> { word("null"); null }
        else -> {
            if (ids == null || c !in '0'..'9') fail("expected an id")
            val index = long()
            if (index >= ids.size) throw IdTableException("id index $index outside a table of ${ids.size}")
            ids[index.toInt()]
        }
    }

    fun booleanOrNull(): Boolean? = when (peek()) {
        't' -> { word("true"); true }
        'f' -> { word("false"); false }
        'n' -> { word("null"); null }
        else -> fail("expected true or false")
    }

    fun longOrNull(): Long? = if (isNull()) null else long()

    fun long(): Long {
        peek()
        val start = at
        val negative = s[at] == '-'
        if (negative) at++
        val digits = at
        var value = 0L
        while (at < s.length) {
            val d = s[at] - '0'
            if (d !in 0..9) break
            value = value * 10 + d
            at++
        }
        if (at == digits) fail("expected a number")
        if (at - digits > 18 || (at < s.length && s[at] in ".eE")) return decimal(start)
        return if (negative) -value else value
    }

    private fun decimal(start: Int): Long {
        at = start
        endOfScalar()
        for (i in start until at) if (s[i] !in "0123456789+-.eE") fail("expected a number")
        return s.substring(start, at).toDoubleOrNull()?.toLong() ?: fail("expected a number")
    }

    fun rawOrNull(): RawJson? {
        if (isNull()) return null
        val start = at
        at = RawCheck(s).end(start)
        return RawJson(s.substring(start, at))
    }

    /** Back to where it was, or on to where a value ends. */
    fun goTo(place: Int) {
        at = place
    }

    /** Passes over any value. */
    fun skip() {
        when (peek()) {
            '"' -> skipString()
            '{', '[' -> skipContainer()
            else -> endOfScalar()
        }
    }

    private fun skipString() {
        var i = at + 1
        while (true) {
            val quote = s.indexOf('"', i)
            if (quote < 0) fail("unterminated string")
            var slashes = 0
            while (s[quote - 1 - slashes] == '\\') slashes++
            i = quote + 1
            if (slashes and 1 == 0) break
        }
        at = i
    }

    private fun skipContainer() {
        var depth = 0
        while (at < s.length) {
            when (val c = s[at]) {
                '"' -> { skipString(); continue }
                '{', '[' -> {
                    if (depth == open.size) open = open.copyOf(depth * 2)
                    open[depth++] = c.code.toByte()
                }
                '}', ']' -> {
                    if (open[--depth].toInt() != c.code - 2) fail("expected another bracket")
                    if (depth == 0) { at++; return }
                }
            }
            at++
        }
        fail("unterminated container")
    }

    private fun endOfScalar() {
        val start = at
        while (at < s.length) {
            val c = s[at]
            if (c == ',' || c == '}' || c == ']' || c <= ' ') break
            if (c == '"' || c == '{' || c == '[' || c == ':') fail("unexpected '$c'")
            at++
        }
        if (at == start) fail("expected a value")
    }
}
