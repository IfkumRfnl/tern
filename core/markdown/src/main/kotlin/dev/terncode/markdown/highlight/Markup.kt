package dev.terncode.markdown.highlight

/**
 * HTML and XML, with the scripts and styles in them. State: 3 bits for where the line begins, 2 for what the open tag
 * will contain, and above those the state of the script or style.
 */
internal class Html : Lexer() {
    private val script = CLike(Dialects.script)
    private val style = Css()

    /** Closing tags that are not on the rest of this line. */
    private var noEnd = false

    override fun scan(state: Int): Int {
        noEnd = false
        var now = state
        while (at < end) now = when (now and MODE) {
            COMMENT -> comment(now)
            TAG -> tag(now)
            DOUBLE -> value(now, '"')
            SINGLE -> value(now, '\'')
            SCRIPT -> embedded(now, script, "</script")
            STYLE -> embedded(now, style, "</style")
            else -> content()
        }
        // An empty line inside a script changes nothing, as the loop above does not run for it.
        return now
    }

    private fun content(): Int {
        if (takeSpace()) return CONTENT
        val char = text[at]
        when {
            looking("<!--") -> { take(at + 4, Token.COMMENT); return COMMENT }
            char == '<' && (isLetter(peek(1)) || peek(1) in "/!?") -> return open()
            char == '&' -> reference()
            else -> plain()
        }
        return CONTENT
    }

    private fun plain() {
        var to = at + 1
        while (to < end && text[to] != '<' && text[to] != '&') to++
        take(to, Token.PLAIN)
    }

    private fun reference() {
        var to = at + 1
        while (to < end && to - at < MAX_REFERENCE && (isWord(text[to]) || text[to] == '#')) to++
        if (to < end && text[to] == ';') take(to + 1, Token.CONSTANT) else takeOne(Token.PLAIN)
    }

    private fun open(): Int {
        val closing = peek(1) == '/'
        val from = if (peek(1) in "/!?") at + 2 else at + 1
        val to = nameEnd(from)
        val inside = when {
            closing -> 0
            isWord(from, to, "script") -> SCRIPT_INSIDE
            isWord(from, to, "style") -> STYLE_INSIDE
            else -> 0
        }
        take(to, Token.TAG)
        return TAG or inside
    }

    private fun isWord(from: Int, to: Int, word: String) = to - from == word.length && text.regionMatches(from, word, 0, word.length, ignoreCase = true)

    private fun nameEnd(from: Int): Int {
        var to = from
        while (to < end && (Lexer.isWord(text[to]) || text[to] in "-:.")) to++
        return to
    }

    private fun tag(state: Int): Int {
        if (takeSpace()) return state
        val char = text[at]
        when {
            char == '>' -> {
                val empty = at > 0 && text[at - 1] == '/'
                takeOne(Token.TAG)
                return if (empty) CONTENT else when (state and INSIDE) {
                    SCRIPT_INSIDE -> SCRIPT
                    STYLE_INSIDE -> STYLE
                    else -> CONTENT
                }
            }
            char == '"' -> { takeOne(Token.STRING); return (state and INSIDE) or DOUBLE }
            char == '\'' -> { takeOne(Token.STRING); return (state and INSIDE) or SINGLE }
            isLetter(char) || char in "@:#" -> take(nameEnd(at + 1), Token.ATTRIBUTE)
            isDigit(char) -> take(skipNumber(at), Token.STRING)
            else -> takeOne(if (char == '/' || char == '?') Token.TAG else Token.PLAIN)
        }
        return state
    }

    private fun value(state: Int, quote: Char): Int {
        var to = at
        while (to < end && text[to] != quote) to++
        take(to + 1, Token.STRING)
        return if (to < end) (state and INSIDE) or TAG else state
    }

    private fun comment(state: Int): Int {
        val to = find("-->", at)
        take(if (to < 0) end else to + 3, Token.COMMENT)
        return if (to < 0) state else CONTENT
    }

    private fun embedded(state: Int, lexer: Lexer, close: String): Int {
        val to = if (noEnd) -1 else findEnd(close)
        noEnd = to < 0
        val until = if (to < 0) end else to
        val inner = lexer.line(text, at, until, state ushr INNER_SHIFT, out)
        at = until
        return if (to < 0) (state and INNER_MASK) or (inner shl INNER_SHIFT) else CONTENT
    }

    private fun findEnd(close: String): Int {
        for (from in at..end - close.length) if (text[from] == '<' && text.regionMatches(from, close, 0, close.length, ignoreCase = true)) return from
        return -1
    }

    private companion object {
        const val MODE = 7
        const val CONTENT = 0
        const val COMMENT = 1
        const val TAG = 2
        const val DOUBLE = 3
        const val SINGLE = 4
        const val SCRIPT = 5
        const val STYLE = 6
        const val INSIDE = 3 shl 3
        const val SCRIPT_INSIDE = 1 shl 3
        const val STYLE_INSIDE = 2 shl 3

        /** Cuts off the outermost of three template expressions inside each other. */
        const val INNER_SHIFT = 8
        const val INNER_MASK = 255
        const val MAX_REFERENCE = 34
    }
}

/** CSS. State: whether a comment is open, and the number of open braces. */
internal class Css : Lexer() {
    override fun scan(state: Int): Int {
        var now = state
        while (at < end) now = if (now and COMMENT != 0) comment(now) else code(now)
        return now
    }

    private fun comment(state: Int): Int {
        val to = find("*/", at)
        take(if (to < 0) end else to + 2, Token.COMMENT)
        return if (to < 0) state else state and COMMENT.inv()
    }

    private fun code(state: Int): Int {
        if (takeSpace()) return state
        val char = text[at]
        val inBlock = state ushr DEPTH_SHIFT > 0
        when {
            char == '/' && peek(1) == '*' -> { take(at + 2, Token.COMMENT); return state or COMMENT }
            char == '"' || char == '\'' -> takeString(at + 1, char)
            char == '{' -> { takeOne(Token.PLAIN); return minOf(state ushr DEPTH_SHIFT, DEPTH_MAX) + 1 shl DEPTH_SHIFT }
            char == '}' -> { takeOne(Token.PLAIN); return maxOf(state ushr DEPTH_SHIFT, 1) - 1 shl DEPTH_SHIFT }
            char == '@' -> take(nameEnd(at + 1), Token.KEYWORD)
            char == '!' -> take(nameEnd(at + 1), Token.KEYWORD)
            char == '#' -> take(nameEnd(at + 1), if (inBlock) Token.NUMBER else Token.CONSTANT)
            char == '.' && !isDigit(peek(1)) -> take(nameEnd(at + 1), Token.ATTRIBUTE)
            isDigit(char) || char == '.' -> number()
            isLetter(char) || char == '-' || char == '$' -> name(inBlock)
            else -> takeOne(Token.PLAIN)
        }
        return state
    }

    private fun number() {
        val to = skipNumber(at)
        take(if (to < end && text[to] == '%') to + 1 else to, Token.NUMBER)
    }

    private fun name(inBlock: Boolean) {
        val to = nameEnd(at + 1)
        val kind = when {
            to < end && text[to] == '(' -> Token.FUNCTION
            to < end && text[to] == ':' && inBlock -> Token.PROPERTY
            inBlock -> Token.PLAIN
            else -> Token.TAG
        }
        take(to, kind)
    }

    private fun nameEnd(from: Int): Int {
        var to = from
        while (to < end && (isWord(text[to]) || text[to] == '-')) to++
        return to
    }

    private companion object {
        const val COMMENT = 1
        const val DEPTH_SHIFT = 1
        const val DEPTH_MAX = 1000
    }
}

/** Unified diffs, also git's. Each line stands for itself. */
internal class Diff : Lexer() {
    override fun scan(state: Int): Int {
        when {
            looking("diff ") -> command(Token.FUNCTION)
            looking("index ") -> command(Token.KEYWORD)
            looking("@@") -> takeRest(Token.HUNK)
            looking("+++") || looking("---") -> mark(3)
            peek() == '+' || peek() == '-' -> mark(1)
            else -> takeRest(Token.PLAIN)
        }
        return 0
    }

    /** The sign is a mark of its own, as in the official client. */
    private fun mark(width: Int) {
        val kind = if (peek() == '+') Token.ADDED else Token.REMOVED
        take(at + width, Token.KEYWORD)
        takeRest(kind)
    }

    /** `diff --git a b`: the command, its options. */
    private fun command(kind: Int) {
        take(skipWord(at), kind)
        while (at < end) {
            if (takeSpace()) continue
            var to = at
            while (to < end && !isSpace(text[to])) to++
            take(to, if (text[at] == '-') Token.PARAMETER else Token.PLAIN)
        }
    }
}
