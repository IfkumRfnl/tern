// Ported from T3 Code packages/client-runtime/src/work-log/commandLabel.ts at 2fe9f932 (`tokenizeShellCommand`, and of
// `splitFirstShellCommand` the question whether a command line has more than one command), MIT, see NOTICE. Arithmetic
// and here-documents are not read: a line with `<<` counts as having more, so its wrapper is kept.
package dev.terncode.feature.thread.model

/** The words of a command line as a shell reads them, quotes removed; null when its quoting does not balance. */
internal object ShellWords {
    fun split(command: String): List<String>? = Reader(command.trim()).run()

    private class Reader(private val input: String) {
        private val tokens = ArrayList<String>()
        private val current = StringBuilder()
        private var quote: String? = null
        private var escaping = false
        private var backticks = false
        private var depth = 0
        private val braces = ArrayList<Int>()
        private var started = false
        private var quoted = false

        fun run(): List<String>? {
            var index = 0
            while (index < input.length) index = step(index) + 1
            if (quote != null || escaping || backticks || depth > 0 || braces.isNotEmpty()) return null
            if (started) tokens += current.toString()
            return tokens
        }

        private fun add(text: CharSequence) {
            current.append(text)
            started = true
        }

        private fun push() {
            tokens += current.toString()
            current.setLength(0)
            started = false
            quoted = false
        }

        /** Reads at [index] and returns the last index it used. */
        private fun step(index: Int): Int {
            val c = input[index]
            val next = input.getOrNull(index + 1)
            when {
                escaping -> {
                    add(c.toString())
                    escaping = false
                    quoted = true
                }
                c == '\\' && quote == "$'" -> return ansiEscape(index)
                c == '\\' && quote != "'" -> backslash(next)
                backticks -> {
                    add(c.toString())
                    if (c == '`') backticks = false
                }
                quote != null -> return quoted(index, c)
                else -> return plain(index, c, next)
            }
            return index
        }

        private fun backslash(next: Char?) {
            val windowsPath = quote == null && WINDOWS_PATH.matches(current)
            // The last one of `dir C:\src\` belongs to the path (T3 6c011901ff).
            if (windowsPath && next == null) {
                add("\\")
                return
            }
            if ((quote == "\"" || windowsPath) && next != null && next != '"' && next != '\\' && next != '$' && next != '`' && next != '\n') {
                add("\\")
                return
            }
            escaping = true
            started = true
        }

        private fun ansiEscape(index: Int): Int {
            // Bytes that follow each other are one stretch of UTF-8: `\xc3\xa9` is one letter.
            val bytes = ArrayList<Byte>()
            var at = index
            while (at < input.length && input[at] == '\\') {
                val (hex, octal) = ANSI_BYTE.matchAt(input, at + 1)?.destructured ?: break
                bytes += (if (hex.isNotEmpty()) hex.toInt(16) else octal.toInt(8)).toByte()
                at += 1 + if (hex.isNotEmpty()) hex.length + 1 else octal.length
            }
            if (bytes.isNotEmpty()) {
                current.append(String(bytes.toByteArray(), Charsets.UTF_8))
                return at - 1
            }
            val unicode = UNICODE.matchAt(input, index + 1)
            val code = unicode?.let { m -> (m.groupValues[1].ifEmpty { m.groupValues[2] }).toLong(16) } ?: -1L
            if (unicode != null && code <= 0x10ffff && code !in 0xd800L..0xdfffL) {
                current.appendCodePoint(code.toInt())
                return index + unicode.value.length
            }
            val next = input.getOrNull(index + 1) ?: run {
                escaping = true
                return index
            }
            current.append(ANSI_ESCAPES[next] ?: "\\$next")
            return index + 1
        }

        private fun quoted(index: Int, c: Char): Int {
            started = true
            if (c == (if (quote == "$'") '\'' else quote!![0])) {
                quote = null
                return index
            }
            if (quote == "\"" && c == '$' && input.getOrNull(index + 1) == '(') {
                val end = ShellSplit.substitutionEnd(input, index + 2)
                current.append(input, index, minOf(input.length, end + 1))
                return end
            }
            current.append(c)
            return index
        }

        private fun plain(index: Int, c: Char, next: Char?): Int {
            val inParameter = braces.lastOrNull() == depth
            when {
                c == '`' -> {
                    add("`")
                    backticks = true
                }
                c == '$' && next == '{' -> {
                    add("\${")
                    braces.add(depth)
                    return index + 1
                }
                c == '{' && inParameter -> {
                    add("{")
                    braces.add(depth)
                }
                c == '}' && inParameter -> {
                    add("}")
                    braces.removeAt(braces.size - 1)
                }
                (c == '$' || (inParameter && (c == '<' || c == '>'))) && next == '(' -> {
                    add("$c(")
                    depth++
                    return index + 1
                }
                c == '(' && !inParameter -> {
                    add("(")
                    depth++
                }
                c == ')' && !inParameter && depth > 0 -> {
                    add(")")
                    depth--
                }
                c == '$' && next == '$' -> {
                    add("$$")
                    return index + 1
                }
                c == '$' && (next == '\'' || next == '"') -> {
                    quote = if (next == '\'') "$'" else "\""
                    started = true
                    quoted = true
                    return index + 1
                }
                c == '"' || c == '\'' -> {
                    quote = c.toString()
                    started = true
                    quoted = true
                }
                else -> word(c, next)
            }
            return index
        }

        private fun word(c: Char, next: Char?) {
            val outside = depth == 0 && braces.isEmpty()
            if (outside && started && (((c == '<' || c == '>') && (quoted || !REDIRECTION.matches(current))) || (c == '&' && next == '>'))) push()
            if (c.isWhitespace()) {
                if (!outside) add(c.toString()) else if (started) push()
                return
            }
            add(c.toString())
        }
    }

    private val WINDOWS_PATH = Regex("""(?:[A-Za-z]:|\.{1,2})(?:\\\S*)?""")
    private val REDIRECTION = Regex("""(?:(?:\d+|\*|\{[A-Za-z_][A-Za-z0-9_]*\})?[<>]*|&>?)""")
    private val ANSI_BYTE = Regex("""x([\dA-Fa-f]{1,2})|([0-7]{1,3})""")
    private val UNICODE = Regex("""u([\dA-Fa-f]{1,4})|U([\dA-Fa-f]{1,8})""")
    private val ANSI_ESCAPES = mapOf(
        'a' to "\u0007", 'b' to "\b", 'e' to "\u001b", 'E' to "\u001b", 'f' to "\u000c", 'n' to "\n", 'r' to "\r",
        't' to "\t", 'v' to "\u000b", '\\' to "\\", '\'' to "'", '"' to "\"", '?' to "?",
    )
}

/** Whether a command line holds more than one command: `a && b`, `a; b`, `a | b`, a line break, a here-document. */
internal object ShellSplit {
    fun hasRest(command: String): Boolean {
        var quote: String? = null
        var escaping = false
        var backticks = false
        var comment = false
        var depth = 0
        var index = 0
        while (index < command.length) {
            val c = command[index]
            val next = command.getOrNull(index + 1)
            when {
                comment -> if (c == '\n') return true
                escaping -> escaping = false
                c == '\\' && quote != "'" -> escaping = true
                backticks -> if (c == '`') backticks = false
                quote != null -> {
                    if (quote == "\"" && c == '$' && next == '(') index = substitutionEnd(command, index + 2)
                    else if (c == (if (quote == "$'") '\'' else quote[0])) quote = null
                }
                c == '$' && next == '\'' -> quote = "$'".also { index++ }
                c == '"' || c == '\'' -> quote = c.toString()
                c == '`' -> backticks = true
                c == '#' && (index == 0 || command[index - 1].isWhitespace() || command[index - 1] in ";&|(") && depth == 0 -> comment = true
                (c == '$' || c == '<' || c == '>') && next == '(' -> depth++.also { index++ }
                c == '(' -> depth++
                c == ')' && depth > 0 -> depth--
                depth > 0 -> Unit
                c == '<' && next == '<' -> return true
                c == '>' && next == '|' -> index++
                isSeparator(command, index) -> return true
            }
            index++
        }
        return false
    }

    private fun isSeparator(command: String, index: Int): Boolean {
        val c = command[index]
        if (c != ';' && c != '&' && c != '|' && c != '\n') return false
        if (c != '&') return true
        val before = command.getOrNull(index - 1)
        val after = command.getOrNull(index + 1)
        return after == '&' || !(before == '>' || before == '<' || after == '>')
    }

    /** The index of the `)` that closes a `$(` whose inside starts at [from]; the end of [text] when none does. */
    fun substitutionEnd(text: String, from: Int): Int {
        var depth = 1
        var quote: Char? = null
        var index = from
        while (index < text.length) {
            val c = text[index]
            when {
                c == '\\' && quote != '\'' -> index++
                quote != null -> if (c == quote) quote = null
                c == '"' || c == '\'' -> quote = c
                c == '(' -> depth++
                c == ')' -> if (--depth == 0) return index
            }
            index++
        }
        return text.length
    }
}
