package dev.terncode.protocol.json

class JsonScanException(message: String) : RuntimeException(message)

/** Walks JSON text without building values. Assumes well-formed input and throws [JsonScanException] when it is not. */
object JsonScan {
    fun skipSpace(s: String, from: Int): Int {
        var i = from
        while (i < s.length) {
            val c = s[i]
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') return i
            i++
        }
        return i
    }

    /** Index just past the string whose opening quote is at [start]. */
    fun endOfString(s: String, start: Int): Int {
        if (start >= s.length || s[start] != '"') fail("expected a string", start)
        var i = start + 1
        while (true) {
            // indexOf is an intrinsic on ART and HotSpot: long message bodies are skipped fast.
            val quote = s.indexOf('"', i)
            if (quote < 0) fail("unterminated string", start)
            var slashes = 0
            while (quote - 1 - slashes > start && s[quote - 1 - slashes] == '\\') slashes++
            if (slashes % 2 == 0) return quote + 1
            i = quote + 1
        }
    }

    /** Index just past the value that starts at [start]. */
    fun endOfValue(s: String, start: Int): Int {
        if (start >= s.length) fail("expected a value", start)
        return when (s[start]) {
            '"' -> endOfString(s, start)
            '{', '[' -> endOfContainer(s, start)
            else -> endOfScalar(s, start)
        }
    }

    private fun endOfContainer(s: String, start: Int): Int {
        var depth = 0
        var i = start
        while (i < s.length) {
            when (s[i]) {
                '"' -> { i = endOfString(s, i); continue }
                '{', '[' -> depth++
                '}', ']' -> if (--depth == 0) return i + 1
            }
            i++
        }
        fail("unterminated container", start)
    }

    private fun endOfScalar(s: String, start: Int): Int {
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (c == ',' || c == '}' || c == ']' || c <= ' ') break
            i++
        }
        if (i == start) fail("expected a value", start)
        return i
    }

    /**
     * Calls [field] with the key range (quotes excluded) and value range of each member of the object
     * at [start], until it returns false. Keys are compared raw: T3's keys never need escapes.
     */
    inline fun forEachField(s: String, start: Int, field: (keyStart: Int, keyEnd: Int, valueStart: Int, valueEnd: Int) -> Boolean) {
        var i = skipSpace(s, start)
        if (i >= s.length || s[i] != '{') throw JsonScanException("expected an object at $i")
        i = skipSpace(s, i + 1)
        while (i < s.length && s[i] != '}') {
            val keyEnd = endOfString(s, i)
            val colon = skipSpace(s, keyEnd)
            if (colon >= s.length || s[colon] != ':') throw JsonScanException("expected ':' at $colon")
            val valueStart = skipSpace(s, colon + 1)
            val valueEnd = endOfValue(s, valueStart)
            if (!field(i + 1, keyEnd - 1, valueStart, valueEnd)) return
            i = skipSpace(s, valueEnd)
            if (i < s.length && s[i] == ',') i = skipSpace(s, i + 1)
        }
    }

    /** Calls [element] with the range of each element of the array at [start]. */
    inline fun forEachElement(s: String, start: Int, element: (start: Int, end: Int) -> Unit) {
        var i = skipSpace(s, start)
        if (i >= s.length || s[i] != '[') throw JsonScanException("expected an array at $i")
        i = skipSpace(s, i + 1)
        while (i < s.length && s[i] != ']') {
            val end = endOfValue(s, i)
            element(i, end)
            i = skipSpace(s, end)
            if (i < s.length && s[i] == ',') i = skipSpace(s, i + 1)
        }
    }

    /** Like [forEachField], but [field] gets only the value's start, handles the value itself and returns its end. Returns the object's end. */
    inline fun walkFields(s: String, start: Int, field: (keyStart: Int, keyEnd: Int, valueStart: Int) -> Int): Int {
        var i = skipSpace(s, start)
        if (i >= s.length || s[i] != '{') throw JsonScanException("expected an object at $i")
        i = skipSpace(s, i + 1)
        while (i < s.length && s[i] != '}') {
            val keyEnd = endOfString(s, i)
            val colon = skipSpace(s, keyEnd)
            if (colon >= s.length || s[colon] != ':') throw JsonScanException("expected ':' at $colon")
            i = skipSpace(s, field(i + 1, keyEnd - 1, skipSpace(s, colon + 1)))
            if (i < s.length && s[i] == ',') i = skipSpace(s, i + 1)
        }
        if (i >= s.length) throw JsonScanException("unterminated object")
        return i + 1
    }

    /** Calls [element] with each element's start; it returns the element's end. Returns the array's end. */
    inline fun walkElements(s: String, start: Int, element: (start: Int) -> Int): Int {
        var i = skipSpace(s, start)
        if (i >= s.length || s[i] != '[') throw JsonScanException("expected an array at $i")
        i = skipSpace(s, i + 1)
        while (i < s.length && s[i] != ']') {
            i = skipSpace(s, element(i))
            if (i < s.length && s[i] == ',') i = skipSpace(s, i + 1)
        }
        if (i >= s.length) throw JsonScanException("unterminated array")
        return i + 1
    }

    /** Key ranges and value starts of the object at the start of [s], until [field] returns false. Values after that are never scanned. */
    inline fun forEachFieldStart(s: String, field: (keyStart: Int, keyEnd: Int, valueStart: Int) -> Boolean) {
        walkFields(s, 0) { ks, ke, vs ->
            if (!field(ks, ke, vs)) return
            endOfValue(s, vs)
        }
    }

    fun regionEquals(s: String, start: Int, end: Int, expected: String): Boolean =
        end - start == expected.length && s.startsWith(expected, start)

    /** The string in the range, quotes included in the range. Null when it has escapes or is not a string. */
    fun plainString(s: String, start: Int, end: Int): String? {
        if (end - start < 2 || s[start] != '"') return null
        for (k in start + 1 until end - 1) if (s[k] == '\\') return null
        return s.substring(start + 1, end - 1)
    }

    private fun fail(what: String, at: Int): Nothing = throw JsonScanException("$what at $at")
}
