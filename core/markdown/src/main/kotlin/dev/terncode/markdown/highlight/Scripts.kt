package dev.terncode.markdown.highlight

/** Python. State: the string that goes on, one of the constants below. */
internal class Python : Lexer() {
    override fun scan(state: Int): Int {
        var now = state
        takeSpace()
        if (now == 0 && peek() == '@' && isLetter(peek(1))) decorator()
        while (at < end) now = if (now == 0) code() else string(now)
        // A string in one quote goes on only after a backslash.
        val isOpen = now == 0 || now == TRIPLE_DOUBLE || now == TRIPLE_SINGLE || continues()
        return if (isOpen) now else 0
    }

    private fun continues() = end > 0 && text[end - 1] == '\\'

    private fun decorator() {
        var to = skipWord(at + 1)
        while (to < end && text[to] == '.') to = skipWord(to + 1)
        take(to, Token.ATTRIBUTE)
    }

    private fun code(): Int {
        if (takeSpace()) return 0
        val char = text[at]
        when {
            char == '#' -> takeRest(Token.COMMENT)
            char == '"' || char == '\'' -> return open(at)
            isLetter(char) -> return name()
            isDigit(char) || (char == '.' && isDigit(peek(1))) -> take(skipNumber(at), Token.NUMBER)
            else -> takeOne(signKind(char))
        }
        return 0
    }

    private fun name(): Int {
        val to = skipWord(at + 1)
        val isPrefix = to - at <= 2 && to < end && (text[to] == '"' || text[to] == '\'') && (at until to).all { text[it] in "rRbBuUfFtT" }
        if (isPrefix) return open(to)
        val kind = WORDS.kind(text, at, to)
        take(to, if (kind >= 0) kind else nameKind(at, to))
        return 0
    }

    private fun open(quote: Int): Int {
        val char = text[quote]
        val triple = quote + 2 < end && text[quote + 1] == char && text[quote + 2] == char
        take(quote + if (triple) 3 else 1, Token.STRING)
        return if (char == '"') (if (triple) TRIPLE_DOUBLE else DOUBLE) else if (triple) TRIPLE_SINGLE else SINGLE
    }

    private fun string(state: Int): Int {
        val quote = if (state == TRIPLE_DOUBLE || state == DOUBLE) '"' else '\''
        val triple = state == TRIPLE_DOUBLE || state == TRIPLE_SINGLE
        var to = at
        while (to < end) {
            val char = text[to]
            if (char == '\\') {
                to++
            } else if (char == quote && (!triple || (to + 2 < end && text[to + 1] == quote && text[to + 2] == quote))) {
                take(to + if (triple) 3 else 1, Token.STRING)
                return 0
            }
            to++
        }
        takeRest(Token.STRING)
        return state
    }

    private companion object {
        const val TRIPLE_DOUBLE = 1
        const val TRIPLE_SINGLE = 2
        const val DOUBLE = 3
        const val SINGLE = 4
        val WORDS = Words(
            Token.KEYWORD to "as assert async await break class continue def del elif else except finally for from global if import lambda match case " +
                "nonlocal pass raise return try while with yield type",
            Token.OPERATOR to "and in is not or",
            Token.SPECIAL to "self cls",
            Token.TYPE to "int float str bytes bool list dict set tuple object complex frozenset bytearray type",
            Token.BOOLEAN to "True False",
            Token.CONSTANT to "None NotImplemented Ellipsis __name__ __file__",
        )
    }
}

/**
 * Shell. State: 3 bits for what goes on (a quoted string or a here-document), and for the latter whether its end may
 * be indented and a hash of its delimiter.
 */
internal class Shell : Lexer() {
    /** A here-document that begins on the next line. */
    private var pending = 0

    /** Whether the next word is a command. Its arguments are variables, as in the official client. */
    private var command = true

    override fun scan(state: Int): Int {
        pending = 0
        command = true
        if (state and MODE == DOCUMENT) return document(state)
        var now = state
        while (at < end) now = when (now) {
            DOUBLE -> double()
            SINGLE -> single()
            else -> code()
        }
        return if (now == 0) pending else now
    }

    private fun document(state: Int): Int {
        var from = at
        if (state and INDENTED != 0) while (from < end && text[from] == '\t') from++
        val ends = end > from && hash(from, end, HASH_BITS) == state ushr HASH_SHIFT
        takeRest(if (ends) Token.KEYWORD else Token.STRING)
        return if (ends) 0 else state
    }

    private fun code(): Int {
        if (takeSpace()) return 0
        val char = text[at]
        when {
            char == '#' && startsWord() -> takeRest(Token.COMMENT)
            char == '"' -> { takeOne(Token.STRING); command = false; return DOUBLE }
            char == '\'' -> { takeOne(Token.STRING); command = false; return SINGLE }
            char == '\\' -> take(at + 2, Token.PLAIN)
            char == '$' -> variable()
            char == '<' && peek(1) == '<' -> redirect()
            isWord(char) || char in "-./~%@" -> word()
            else -> sign(char)
        }
        return 0
    }

    private fun sign(char: Char) {
        val kind = when (char) {
            '[', ']', '(', ')', '{', '}' -> Token.PUNCTUATION
            ';', '|', '&', '<', '>', '=', '!' -> Token.OPERATOR
            else -> Token.PLAIN
        }
        command = char in ";|&({!"
        takeOne(kind)
    }

    private fun startsWord() = at == 0 || text[at - 1] == '\n' || isSpace(text[at - 1]) || text[at - 1] in ";(&|"

    private fun word() {
        var to = at
        while (to < end && (isWord(text[to]) || text[to] in "-./~%@:,#")) to++
        val kind = if (startsWord()) WORDS.kind(text, at, to) else -1
        val isName = isLetter(text[at]) && to < end && (text[to] == '=' || (text[to] == '+' && to + 1 < end && text[to + 1] == '='))
        val shown = when {
            kind >= 0 -> kind
            isName -> Token.VARIABLE
            to + 1 < end && text[to] == '(' && text[to + 1] == ')' -> Token.FUNCTION
            digits(at, to) -> Token.NUMBER
            command -> Token.FUNCTION
            else -> Token.VARIABLE
        }
        // `then cmd`, `A=1 cmd`.
        command = isName || (kind == Token.KEYWORD && STARTERS.kind(text, at, to) >= 0)
        take(to, shown)
    }

    private fun digits(from: Int, to: Int): Boolean {
        for (index in from until to) if (!isDigit(text[index])) return false
        return true
    }

    private fun variable() {
        val next = peek(1)
        command = false
        when {
            next == '{' -> {
                val to = find("}", at)
                take(if (to < 0) end else to + 1, Token.VARIABLE)
            }
            next == '(' -> {
                take(at + 2, Token.KEYWORD)
                command = true
            }
            isLetter(next) -> take(skipWord(at + 1), Token.VARIABLE)
            isDigit(next) || next in "@*#?$!-" -> take(at + 2, Token.VARIABLE)
            else -> takeOne(Token.PLAIN)
        }
    }

    private fun redirect() {
        if (peek(2) == '<') return take(at + 3, Token.PLAIN)
        val indented = peek(2) == '-'
        var from = skipSpace(at + if (indented) 3 else 2)
        val quote = if (from < end && (text[from] == '"' || text[from] == '\'')) text[from++] else ' '
        var to = from
        while (to < end && (isWord(text[to]) || text[to] == '-')) to++
        if (to == from) return take(at + 2, Token.PLAIN)
        pending = DOCUMENT or (if (indented) INDENTED else 0) or (hash(from, to, HASH_BITS) shl HASH_SHIFT)
        take(if (quote != ' ') to + 1 else to, Token.KEYWORD)
    }

    private fun double(): Int {
        var to = at
        while (to < end) {
            when (text[to]) {
                '\\' -> to++
                '"' -> { take(to + 1, Token.STRING); return 0 }
                '$' -> {
                    take(to, Token.STRING)
                    variableInString()
                    to = at - 1
                }
            }
            to++
        }
        takeRest(Token.STRING)
        return DOUBLE
    }

    private fun variableInString() = if (peek(1) == '{' || isLetter(peek(1))) variable() else takeOne(Token.STRING)

    private fun single(): Int {
        val to = find("'", at)
        take(if (to < 0) end else to + 1, Token.STRING)
        return if (to < 0) SINGLE else 0
    }

    private companion object {
        const val MODE = 7
        const val DOUBLE = 1
        const val SINGLE = 2
        const val DOCUMENT = 3
        const val INDENTED = 8
        const val HASH_SHIFT = 4
        const val HASH_BITS = 27
        val WORDS = Words(
            Token.KEYWORD to "if then else elif fi for while until do done case esac in select function time coproc return exit break continue local export " +
                "readonly declare typeset unset shift eval exec source trap set alias",
            Token.FUNCTION to "echo cd pwd ls cat grep sed awk find xargs sort uniq head tail cut tr wc mkdir rm cp mv ln touch chmod chown curl wget tar git " +
                "npm pnpm yarn npx node python python3 pip cargo go docker kubectl make sudo ssh scp adb test printf read kill sleep which apt brew gradle",
            Token.BOOLEAN to "true false",
        )

        /** Keywords after which a command comes. */
        val STARTERS = Words(Token.KEYWORD to "then do else elif if while until time exec")
    }
}

/** SQL, with the quotes of its dialects. State: 2 bits for what goes on, and a hash of a dollar quote's tag. */
internal class Sql : Lexer() {
    override fun scan(state: Int): Int {
        var now = state
        while (at < end) now = when (now and MODE) {
            COMMENT -> comment()
            STRING -> string()
            DOLLAR -> dollar(now)
            else -> code()
        }
        return now
    }

    private fun code(): Int {
        if (takeSpace()) return 0
        val char = text[at]
        when {
            char == '-' && peek(1) == '-' -> takeRest(Token.COMMENT)
            char == '/' && peek(1) == '*' -> { take(at + 2, Token.COMMENT); return COMMENT }
            char == '\'' -> { takeOne(Token.STRING); return STRING }
            char == '"' || char == '`' -> takeString(at + 1, char, Token.PROPERTY)
            char == '$' && tagEnd(at) >= 0 -> {
                val to = tagEnd(at)
                val hash = hash(at, to, HASH_BITS)
                take(to, Token.STRING)
                return DOLLAR or (hash shl MODE_BITS)
            }
            isLetter(char) -> name()
            isDigit(char) || (char == '.' && isDigit(peek(1))) -> take(skipNumber(at), Token.NUMBER)
            else -> takeOne(Token.PLAIN)
        }
        return 0
    }

    private fun name() {
        val to = skipWord(at + 1)
        val kind = WORDS.kind(text, at, to)
        take(to, if (kind >= 0) kind else if (to < end && text[to] == '(') Token.FUNCTION else Token.PLAIN)
    }

    private fun comment(): Int {
        val to = find("*/", at)
        take(if (to < 0) end else to + 2, Token.COMMENT)
        return if (to < 0) COMMENT else 0
    }

    private fun string(): Int {
        val to = find("'", at)
        take(if (to < 0) end else to + 1, Token.STRING)
        return if (to < 0) STRING else 0
    }

    /** After `$tag$` at [from], or -1. Tags are short. */
    private fun tagEnd(from: Int): Int {
        var to = from + 1
        while (to < end && to - from < MAX_TAG && isWord(text[to])) to++
        return if (to < end && text[to] == '$') to + 1 else -1
    }

    private fun dollar(state: Int): Int {
        var from = at
        while (from < end) {
            val to = if (text[from] == '$') tagEnd(from) else -1
            if (to >= 0 && hash(from, to, HASH_BITS) == state ushr MODE_BITS) {
                take(to, Token.STRING)
                return 0
            }
            from++
        }
        takeRest(Token.STRING)
        return state
    }

    private companion object {
        const val MODE_BITS = 2
        const val MODE = 3
        const val COMMENT = 1
        const val STRING = 2
        const val DOLLAR = 3
        const val HASH_BITS = 29
        const val MAX_TAG = 32
        val WORDS = Words(
            Token.KEYWORD to "add all alter analyze and any as asc begin between by cascade case check collate column commit conflict constraint create cross " +
                "current database default deferrable delete desc distinct do drop each else end except exists explain filter first following for foreign " +
                "from full function grant group having if ignore immediate in index inner insert instead intersect into is isnull join key last lateral " +
                "left like limit natural not nothing notnull nulls of offset on or order outer over partition plan pragma preceding primary procedure " +
                "range recursive references reindex release rename replace restrict returning returns revoke right rollback row rows savepoint schema " +
                "select set table temp temporary then to transaction trigger truncate unbounded union unique update using vacuum values view virtual when " +
                "where window with without language declare perform raise return loop while",
            Token.TYPE to "bigint binary bit blob boolean bytea char character date datetime decimal double float int integer interval json jsonb numeric " +
                "nvarchar precision real serial smallint text time timestamp timestamptz tinyint uuid varchar",
            Token.CONSTANT to "true false null current_date current_time current_timestamp",
            ignoreCase = true,
        )
    }
}
