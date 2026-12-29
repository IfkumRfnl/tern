package dev.terncode.markdown.highlight

/** Kotlin, Java, JavaScript and TypeScript, Rust, Go, C and C++. */
internal class CLike(dialect: Dialect) : CLikeStrings(dialect) {
    /** A regular expression was looked for on this line and did not end. */
    private var noRegex = false

    override fun scan(state: Int): Int {
        afterValue = false
        noRegex = false
        var now = state
        if (dialect.preprocessor && now and MODE == CODE) directive()
        while (at < end) now = when (now and MODE) {
            COMMENT -> comment(now)
            STRING -> string(now)
            RAW -> raw(now)
            else -> code(now)
        }
        // A string in single quotes or with templates ends with its line.
        val open = now and MODE == STRING && detail(now) == LINE_TEMPLATE
        return if (open) now and (MODE or DETAIL).inv() else now
    }

    private fun code(state: Int): Int {
        if (takeSpace()) return state
        val char = text[at]
        return when {
            isLetter(char) || (char == '$' && dialect.script) -> name(state)
            isDigit(char) || (char == '.' && isDigit(peek(1))) -> number(state)
            char == '/' -> slash(state)
            char == '"' || char == '\'' || char == '`' -> quote(state, char)
            char == '{' || char == '}' -> brace(state, char)
            else -> sign(state, char)
        }
    }

    private fun name(state: Int): Int {
        var to = skipWord(at + 1)
        if (dialect.script) while (to < end && text[to] == '$') to = skipWord(to + 1)
        if (to < end) rawPrefix(state, to)?.let { return it }
        val kind = dialect.words.kind(text, at, to)
        afterValue = kind < 0 || kind == Token.CONSTANT || kind == Token.BOOLEAN || kind == Token.SPECIAL
        // A `!` before the bracket is a macro in Rust.
        val macro = dialect.rust && to + 1 < end && text[to] == '!' && text[to + 1] in "([{"
        val shown = when {
            kind >= 0 -> kind
            macro -> Token.FUNCTION
            dialect.script && isAttribute(to) -> Token.ATTRIBUTE
            // `items.map { … }` calls a function in Kotlin.
            dialect.templates && skipSpace(to).let { it < end && text[it] == '{' } && text[at] !in 'A'..'Z' -> Token.FUNCTION
            else -> qualified(at, to)
        }
        take(to, shown)
        return state
    }

    /** `std::` is a namespace, and in C++ `std::string` a type. */
    private fun qualified(from: Int, to: Int): Int {
        val kind = nameKind(from, to)
        if (!dialect.rust && !dialect.preprocessor || kind == Token.FUNCTION) return kind
        val lower = text[from] !in 'A'..'Z'
        if (lower && to + 1 < end && text[to] == ':' && text[to + 1] == ':') return Token.SPECIAL
        val afterColons = from - 2 >= begin && text[from - 1] == ':' && text[from - 2] == ':'
        return if (lower && afterColons && dialect.preprocessor) Token.TYPE else kind
    }

    /** `name="` or `name={`, without spaces, as in JSX. */
    private fun isAttribute(to: Int) = to + 1 < end && text[to] == '=' && (text[to + 1] == '"' || text[to + 1] == '{')

    private fun number(state: Int): Int {
        take(skipNumber(at, if (dialect.preprocessor) '\'' else '_'), Token.NUMBER)
        afterValue = true
        return state
    }

    private fun slash(state: Int): Int {
        when (peek(1)) {
            '/' -> takeRest(Token.COMMENT)
            '*' -> {
                take(at + 2, Token.COMMENT)
                return enter(state, COMMENT, 1)
            }
            else -> if (!regex()) takeOne(Token.OPERATOR)
        }
        return state
    }

    private fun regex(): Boolean {
        if (!dialect.script || afterValue || noRegex) {
            afterValue = false
            return false
        }
        val to = regexEnd()
        noRegex = to < 0
        if (to < 0) return false
        take(skipWord(to), Token.REGEX)
        afterValue = true
        return true
    }

    private fun regexEnd(): Int {
        var inClass = false
        var to = at + 1
        while (to < end) {
            when (text[to]) {
                '\\' -> to++
                '[' -> inClass = true
                ']' -> inClass = false
                '/' -> if (!inClass) return to + 1
            }
            to++
        }
        return -1
    }

    private fun quote(state: Int, char: Char): Int {
        afterValue = true
        if (char == '`') return backtick(state)
        if (char == '\'' && dialect.rust) return rustQuote(state)
        if (char == '"' && dialect.textBlocks && peek(1) == '"' && peek(2) == '"') {
            take(at + 3, Token.STRING)
            return enter(state, STRING, if (dialect.templates) BLOCK_TEMPLATE else TEXT_BLOCK)
        }
        if (char == '"' && dialect.templates) {
            takeOne(Token.STRING)
            return enter(state, STRING, LINE_TEMPLATE)
        }
        if (char == '"' && dialect.rust) {
            takeOne(Token.STRING)
            return enter(state, STRING, TEXT)
        }
        takeString(at + 1, char)
        return state
    }

    private fun backtick(state: Int): Int {
        val mode = dialect.backtick
        if (mode == Dialect.Backtick.NAME) { takeString(at + 1, '`', Token.PLAIN); return state }
        takeOne(if (mode == Dialect.Backtick.NONE) Token.PLAIN else Token.STRING)
        return when (mode) {
            Dialect.Backtick.TEMPLATE -> enter(state, STRING, SCRIPT_TEMPLATE)
            Dialect.Backtick.RAW -> enter(state, STRING, RAW_TICK)
            else -> state
        }
    }

    /** `'a'` and `'\n'` are characters, `'a` is a lifetime. */
    private fun rustQuote(state: Int): Int {
        val width = if (peek(1).isHighSurrogate()) 2 else 1
        when {
            peek(1) == '\\' -> takeString(at + 1, '\'')
            peek(1 + width) == '\'' -> take(at + 2 + width, Token.STRING)
            else -> {
                take(skipWord(at + 1), Token.SPECIAL)
                afterValue = false
            }
        }
        return state
    }

    private fun sign(state: Int, char: Char): Int {
        when {
            char == '@' && dialect.annotations && isLetter(peek(1)) -> take(skipWord(at + 1), Token.ATTRIBUTE)
            char == '#' && dialect.rust && (peek(1) == '[' || (peek(1) == '!' && peek(2) == '[')) -> {
                val to = find("]", at)
                take(if (to < 0) end else to + 1, Token.ATTRIBUTE)
            }
            char == '<' && dialect.script && !afterValue && tag() -> Unit
            else -> takeOne(signKind(char))
        }
        afterValue = char == ')' || char == ']'
        return state
    }

    private fun tag(): Boolean {
        val from = if (peek(1) == '/') at + 2 else at + 1
        if (from < end && text[from] == '>') { take(from + 1, Token.TAG); return true }
        if (from >= end || !isLetter(text[from])) return false
        var to = skipWord(from)
        while (to < end && (text[to] == '.' || text[to] == '-' || text[to] == ':')) to = skipWord(to + 1)
        take(to, Token.TAG)
        return true
    }

    private fun directive() {
        takeSpace()
        if (peek() != '#') return
        val word = skipSpace(at + 1)
        val to = skipWord(word)
        val include = text.startsWith("include", word) && to == word + INCLUDE
        take(to, Token.KEYWORD)
        takeSpace()
        if (!include || peek() != '<') return
        val close = find(">", at)
        take(if (close < 0) end else close + 1, Token.STRING)
    }

    private companion object { const val INCLUDE = 7 }
}
