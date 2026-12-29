package dev.terncode.markdown.highlight

/**
 * What can go over the end of a line in the languages of [CLike]: comments, strings, and the code inside them.
 *
 * State: what the line is in (3 bits), its detail (5 bits: depth of a comment, kind of a string, hash of a raw
 * string's delimiter), and up to three strings around the code of a template expression, 8 bits each: the kind of
 * string and the number of braces open in the expression. A fourth level reads as text.
 */
internal abstract class CLikeStrings(protected val dialect: Dialect) : Lexer() {
    /** Whether what comes before is a value, so that `/` divides and `<` compares. */
    protected var afterValue = false

    /** `r"`, `br#"`, `R"x(`: a raw string whose prefix is the name up to [to]. Null when it is none. */
    protected fun rawPrefix(state: Int, to: Int): Int? {
        if (to - at > MAX_PREFIX) return null
        val last = text[to - 1]
        if (dialect.preprocessor && last == 'R' && text[to] == '"') return cppRaw(state, to + 1)
        if (!dialect.rust || last != 'r') return null
        var quote = to
        while (quote < end && text[quote] == '#' && quote - to < MAX_HASHES) quote++
        if (quote >= end || text[quote] != '"') return null
        take(quote + 1, Token.STRING)
        return enter(state, RAW, quote - to)
    }

    private fun cppRaw(state: Int, from: Int): Int? {
        var open = from
        while (open < end && open - from <= MAX_DELIMITER && text[open] != '(' && text[open] != '"') open++
        if (open >= end || text[open] != '(') return null
        val detail = hash(from, open, DETAIL_BITS)
        take(open + 1, Token.STRING)
        return enter(state, RAW, detail)
    }

    protected fun raw(state: Int): Int {
        for (from in at until end) {
            val to = if (dialect.rust) rustEnd(from, detail(state)) else cppEnd(from, detail(state))
            if (to < 0) continue
            take(to, Token.STRING)
            afterValue = true
            return leave(state)
        }
        takeRest(Token.STRING)
        return state
    }

    private fun rustEnd(from: Int, hashes: Int): Int {
        if (text[from] != '"' || from + hashes >= end) return -1
        for (index in 1..hashes) if (text[from + index] != '#') return -1
        return from + hashes + 1
    }

    private fun cppEnd(from: Int, hash: Int): Int {
        if (text[from] != ')') return -1
        var quote = from + 1
        while (quote < end && quote - from <= MAX_DELIMITER + 1 && text[quote] != '"') quote++
        return if (quote < end && text[quote] == '"' && hash(from + 1, quote, DETAIL_BITS) == hash) quote + 1 else -1
    }

    protected fun comment(state: Int): Int {
        var depth = detail(state)
        var to = at
        while (to < end - 1) {
            if (text[to] == '*' && text[to + 1] == '/') {
                to += 2
                if (--depth > 0 && dialect.nestedComments) continue
                take(to, Token.COMMENT)
                return leave(state)
            }
            if (dialect.nestedComments && text[to] == '/' && text[to + 1] == '*') {
                if (depth < DETAIL_MAX) depth++
                to++
            }
            to++
        }
        takeRest(Token.COMMENT)
        return enter(state, COMMENT, depth)
    }

    protected fun string(state: Int): Int {
        val kind = detail(state)
        var to = at
        while (to < end) {
            val char = text[to]
            when {
                char == '\\' && kind != BLOCK_TEMPLATE && kind != RAW_TICK -> {
                    take(to, Token.STRING)
                    takeEscape()
                    to = at - 1
                }
                char == '$' && isTemplate(kind) -> {
                    val opened = hole(state, kind, to)
                    if (opened >= 0) return opened
                    if (at > to) to = at - 1
                }
                closes(kind, to) -> {
                    take(to + if (kind == BLOCK_TEMPLATE || kind == TEXT_BLOCK) 3 else 1, Token.STRING)
                    return leave(state)
                }
            }
            to++
        }
        takeRest(Token.STRING)
        return state
    }

    private fun isTemplate(kind: Int) = kind == SCRIPT_TEMPLATE || kind == LINE_TEMPLATE || kind == BLOCK_TEMPLATE

    private fun closes(kind: Int, to: Int): Boolean = when (kind) {
        SCRIPT_TEMPLATE, RAW_TICK -> text[to] == '`'
        LINE_TEMPLATE, TEXT -> text[to] == '"'
        else -> text[to] == '"' && to + 2 < end && text[to + 1] == '"' && text[to + 2] == '"' && (to + 3 >= end || text[to + 3] != '"')
    }

    /** `${` goes back to code and gives the state for it. `$name` is taken here. Otherwise -1. */
    private fun hole(state: Int, kind: Int, dollar: Int): Int {
        val next = if (dollar + 1 < end) text[dollar + 1] else ' '
        if (next == '{' && state ushr FULL_SHIFT == 0) {
            take(dollar, Token.STRING)
            take(dollar + 2, Token.KEYWORD)
            afterValue = false
            return ((state ushr FRAMES shl FRAME_BITS) or kind) shl FRAMES
        }
        if (kind != SCRIPT_TEMPLATE && isLetter(next)) {
            take(dollar, Token.STRING)
            take(skipWord(dollar + 1), Token.VARIABLE)
        }
        return -1
    }

    protected fun brace(state: Int, char: Char): Int {
        afterValue = false
        val frame = state ushr FRAMES and FRAME
        val depth = frame ushr KIND_BITS
        if (frame == 0) {
            takeOne(Token.PUNCTUATION)
            return state
        }
        if (char == '}' && depth == 0) {
            takeOne(Token.KEYWORD)
            return enter(state ushr FRAMES ushr FRAME_BITS shl FRAMES, STRING, frame and FRAME_KIND)
        }
        takeOne(Token.PUNCTUATION)
        val next = if (char == '{') minOf(depth + 1, DEPTH_MAX) else depth - 1
        return (state and (FRAME shl FRAMES).inv()) or (((next shl KIND_BITS) or (frame and FRAME_KIND)) shl FRAMES)
    }

    protected fun detail(state: Int) = state and DETAIL ushr MODE_BITS
    protected fun enter(state: Int, mode: Int, detail: Int) = (state and (MODE or DETAIL).inv()) or mode or (minOf(detail, DETAIL_MAX) shl MODE_BITS)
    protected fun leave(state: Int) = state and (MODE or DETAIL).inv()

    protected companion object {
        const val CODE = 0
        const val COMMENT = 1
        const val STRING = 2
        const val RAW = 3

        // Kinds of strings that can go on. The first three can be around a template expression.
        const val SCRIPT_TEMPLATE = 1
        const val LINE_TEMPLATE = 2
        const val BLOCK_TEMPLATE = 3
        const val TEXT_BLOCK = 4
        const val RAW_TICK = 5
        const val TEXT = 6

        const val MODE_BITS = 3
        const val MODE = 7
        const val DETAIL_BITS = 5
        const val DETAIL = 31 shl MODE_BITS
        const val DETAIL_MAX = 31
        const val FRAMES = 8
        const val FRAME_BITS = 8
        const val FRAME = 255
        const val FULL_SHIFT = 24
        const val KIND_BITS = 2
        const val FRAME_KIND = 3
        const val DEPTH_MAX = 63

        const val MAX_PREFIX = 3
        const val MAX_HASHES = 31
        const val MAX_DELIMITER = 16
    }
}
