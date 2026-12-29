package dev.terncode.markdown.highlight

/** JSON, with comments. State: 1 inside a block comment. */
internal class Json : Lexer() {
    override fun scan(state: Int): Int {
        var now = state
        while (at < end) now = if (now == 1) comment() else code()
        return now
    }

    private fun comment(): Int {
        val to = find("*/", at)
        take(if (to < 0) end else to + 2, Token.COMMENT)
        return if (to < 0) 1 else 0
    }

    private fun code(): Int {
        if (takeSpace()) return 0
        val char = text[at]
        when {
            char == '"' -> string()
            char == '/' && peek(1) == '/' -> takeRest(Token.COMMENT)
            char == '/' && peek(1) == '*' -> { take(at + 2, Token.COMMENT); return 1 }
            isDigit(char) || (char == '-' && isDigit(peek(1))) -> take(skipNumber(if (char == '-') at + 1 else at), Token.NUMBER)
            isLetter(char) -> {
                val to = skipWord(at + 1)
                take(to, maxOf(WORDS.kind(text, at, to), Token.PLAIN))
            }
            else -> takeOne(signKind(char))
        }
        return 0
    }

    private fun string() {
        val to = closing(at + 1, '"').let { if (it < 0) end else it }
        val after = skipSpace(to)
        take(to, if (after < end && text[after] == ':') Token.PROPERTY else Token.STRING)
    }

    private companion object {
        val WORDS = Words(Token.BOOLEAN to "true false", Token.CONSTANT to "null")
    }
}

/**
 * YAML. State: 2 bits for what goes on; for a block scalar also the least indent of its lines.
 */
internal class Yaml : Lexer() {
    /** The indent a block scalar of this line must have, or 0. */
    private var block = 0

    override fun scan(state: Int): Int {
        block = 0
        val from = at
        takeSpace()
        val indent = at - from
        if (state and MODE == BLOCK) {
            if (at == end || indent >= state ushr INDENT_SHIFT) {
                takeRest(Token.STRING)
                return state
            }
        }
        var now = if (state and MODE == BLOCK) 0 else state
        if (now == 0) head()
        while (at < end) now = when (now) {
            DOUBLE -> quoted('"', DOUBLE)
            SINGLE -> quoted('\'', SINGLE)
            else -> value(indent)
        }
        return if (now == 0 && block > 0) BLOCK or (block shl INDENT_SHIFT) else now
    }

    /** Dashes and the key. */
    private fun head() {
        while (peek() == '-' && (at + 1 >= end || isSpace(peek(1)))) {
            takeOne(Token.KEYWORD)
            takeSpace()
        }
        if (looking("---") || looking("...")) return take(at + 3, Token.KEYWORD)
        val to = keyEnd()
        if (to >= 0) take(to, Token.PROPERTY)
    }

    /** Where the colon after the key is, or -1. */
    private fun keyEnd(): Int {
        if (peek() in "\"'") {
            val to = closing(at + 1, peek())
            return if (to >= 0 && isColon(to)) to else -1
        }
        for (to in at until end) {
            if (isColon(to)) return to
            if (text[to] == '#' && to > at && isSpace(text[to - 1])) return -1
            if (text[to] in "{}[],") return -1
        }
        return -1
    }

    private fun isColon(to: Int) = to < end && text[to] == ':' && (to + 1 >= end || isSpace(text[to + 1]))

    private fun value(indent: Int): Int {
        if (takeSpace()) return 0
        val char = text[at]
        val startsWord = at == 0 || isSpace(text[at - 1]) || text[at - 1] in "[{,:\n"
        when {
            char == '#' && startsWord -> takeRest(Token.COMMENT)
            char == '"' && startsWord -> { takeOne(Token.STRING); return DOUBLE }
            char == '\'' && startsWord -> { takeOne(Token.STRING); return SINGLE }
            (char == '|' || char == '>') && startsWord -> { block = indent + 1; takeOne(Token.KEYWORD) }
            (char == '&' || char == '*') && startsWord -> take(wordEnd(), Token.CONSTANT)
            char == '!' && startsWord -> take(wordEnd(), Token.TYPE)
            char in "[]{},:" -> takeOne(Token.PLAIN)
            else -> scalar()
        }
        return 0
    }

    private fun wordEnd(): Int {
        var to = at + 1
        while (to < end && !isSpace(text[to]) && text[to] !in "[]{},") to++
        return to
    }

    private fun scalar() {
        val to = wordEnd()
        val kind = WORDS.kind(text, at, to)
        val isNumber = isDigit(text[at]) || (text[at] in "-+." && to - at > 1 && isDigit(text[at + 1]))
        val shown = when {
            kind >= 0 -> kind
            isNumber && skipNumber(if (isDigit(text[at])) at else at + 1) == to -> Token.NUMBER
            else -> Token.PLAIN
        }
        take(to, shown)
    }

    private fun quoted(quote: Char, state: Int): Int {
        val to = if (quote == '"') closing(at, quote) else find("'", at).let { if (it < 0) -1 else it + 1 }
        take(if (to < 0) end else to, Token.STRING)
        return if (to < 0) state else 0
    }

    private companion object {
        const val MODE = 3
        const val DOUBLE = 1
        const val SINGLE = 2
        const val BLOCK = 3
        const val INDENT_SHIFT = 2
        val WORDS = Words(Token.BOOLEAN to "true false yes no on off True False TRUE FALSE", Token.CONSTANT to "null Null NULL ~")
    }
}

/** TOML. State: 1 or 2 inside a multi-line string. */
internal class Toml : Lexer() {
    override fun scan(state: Int): Int {
        var now = state
        takeSpace()
        if (now == 0) head()
        while (at < end) now = when (now) {
            BASIC -> multiline("\"\"\"", BASIC)
            LITERAL -> multiline("'''", LITERAL)
            else -> value()
        }
        return now
    }

    private fun head() {
        if (peek() == '[') {
            val to = find("]", at)
            var close = if (to < 0) end else to + 1
            while (close < end && text[close] == ']') close++
            return take(close, Token.TYPE)
        }
        if (peek() == '#') return
        for (to in at until end) if (text[to] == '=') return take(to, Token.PROPERTY)
    }

    private fun value(): Int {
        if (takeSpace()) return 0
        val char = text[at]
        when {
            char == '#' -> takeRest(Token.COMMENT)
            looking("\"\"\"") -> { take(at + 3, Token.STRING); return BASIC }
            looking("'''") -> { take(at + 3, Token.STRING); return LITERAL }
            char == '"' -> takeString(at + 1, '"')
            char == '\'' -> {
                val to = find("'", at + 1)
                take(if (to < 0) end else to + 1, Token.STRING)
            }
            isDigit(char) -> number()
            isLetter(char) -> {
                val to = skipWord(at + 1)
                take(to, maxOf(WORDS.kind(text, at, to), Token.PLAIN))
            }
            else -> takeOne(Token.PLAIN)
        }
        return 0
    }

    /** Also dates and times. */
    private fun number() {
        var to = skipNumber(at)
        while (to < end && text[to] in "-:." && to + 1 < end && isDigit(text[to + 1])) to = skipNumber(to + 1)
        take(to, Token.NUMBER)
    }

    private fun multiline(close: String, state: Int): Int {
        var to = at
        while (to < end) {
            if (state == BASIC && text[to] == '\\') {
                to++
            } else if (end - to >= close.length && text.startsWith(close, to)) {
                take(to + close.length, Token.STRING)
                return 0
            }
            to++
        }
        takeRest(Token.STRING)
        return state
    }

    private companion object {
        const val BASIC = 1
        const val LITERAL = 2
        val WORDS = Words(Token.BOOLEAN to "true false", Token.CONSTANT to "inf nan")
    }
}
