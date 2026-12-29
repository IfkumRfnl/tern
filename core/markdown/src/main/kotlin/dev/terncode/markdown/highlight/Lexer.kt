package dev.terncode.markdown.highlight

/**
 * Finds the tokens of one line at a time. [line] reads `text[from, to)`, which holds no line break, and returns the
 * state to give to the next line; 0 is the state at the beginning. Reads nothing outside the line, looks ahead over
 * the rest of it at most a fixed number of times, and allocates nothing but room for runs. One thread at a time.
 */
internal abstract class Lexer {
    protected var text = ""
    /** Where the line begins. */
    protected var begin = 0
    protected var at = 0
    protected var end = 0
    protected var out = Runs()

    fun line(text: String, from: Int, to: Int, state: Int, out: Runs): Int {
        this.text = text
        this.out = out
        begin = from
        at = from
        end = to
        val next = scan(state)
        out.add(to, Token.PLAIN)
        return next
    }

    /** From [at] to [end]. What is left over is plain. */
    protected abstract fun scan(state: Int): Int

    /** Zero beyond the end of the line. */
    protected fun peek(ahead: Int = 0): Char = if (at + ahead < end) text[at + ahead] else '\u0000'

    protected fun looking(word: String): Boolean = end - at >= word.length && text.startsWith(word, at)

    /** Everything up to [to] is [kind]. */
    protected fun take(to: Int, kind: Int) {
        at = minOf(to, end)
        out.add(at, kind)
    }

    protected fun takeOne(kind: Int) = take(at + 1, kind)
    protected fun takeRest(kind: Int) = take(end, kind)

    protected fun takeSpace(): Boolean {
        val from = at
        while (at < end && isSpace(text[at])) at++
        if (at > from) out.space(at)
        return at > from
    }

    protected fun skipSpace(from: Int): Int {
        var to = from
        while (to < end && isSpace(text[to])) to++
        return to
    }

    protected fun skipWord(from: Int): Int {
        var to = from
        while (to < end && isWord(text[to])) to++
        return to
    }

    /** Number literals of most languages: digits, letters, underscores, a dot before a digit, a sign after an exponent. */
    protected fun skipNumber(from: Int, separator: Char = '_'): Int {
        val hex = from + 1 < end && text[from] == '0' && (text[from + 1] == 'x' || text[from + 1] == 'X')
        var to = from
        while (to < end) {
            val char = text[to]
            val beforeDigit = to + 1 < end && isDigit(text[to + 1])
            val isPart = when (char) {
                '+', '-' -> !hex && beforeDigit && to > from && (text[to - 1] == 'e' || text[to - 1] == 'E')
                '.' -> beforeDigit && (to == from || text[to - 1] != '.')
                separator -> true
                else -> isWord(char)
            }
            if (!isPart) return to
            to++
        }
        return to
    }

    /** After the closing [quote], or -1 when the line ends first. A backslash takes the next character with it. */
    protected fun closing(from: Int, quote: Char): Int {
        var to = from
        while (to < end) {
            val char = text[to]
            if (char == '\\') to++ else if (char == quote) return to + 1
            to++
        }
        return -1
    }

    /** A string that cannot go over the end of the line. Its escapes have their own colour. */
    protected fun takeString(from: Int, quote: Char, kind: Int = Token.STRING) {
        var to = from
        while (to < end) {
            val char = text[to]
            if (char == '\\' && kind == Token.STRING) {
                take(to, kind)
                takeEscape()
                to = at
                continue
            }
            to += if (char == '\\') 2 else 1
            if (char == quote) break
        }
        take(minOf(to, end), kind)
    }

    /** A backslash at [at] and the character after it, whole. */
    protected fun takeEscape() {
        val width = if (at + 1 < end && text[at + 1].isHighSurrogate()) 3 else 2
        take(at + width, Token.ESCAPE)
    }

    /** Where [word] begins at or after [from], or -1. */
    protected fun find(word: String, from: Int): Int {
        val first = word[0]
        for (to in from..end - word.length) if (text[to] == first && text.startsWith(word, to)) return to
        return -1
    }

    /** The kind of a name: what follows it, how it is written, then what comes before it. */
    protected fun nameKind(from: Int, to: Int): Int {
        if (to < end && text[to] == '(') return Token.FUNCTION
        val first = text[from]
        if (first in 'A'..'Z') {
            for (index in from + 1 until to) if (text[index] in 'a'..'z') return Token.TYPE
            return if (to - from > 1) Token.CONSTANT else Token.TYPE
        }
        return if (member(from)) Token.PROPERTY else Token.VARIABLE
    }

    /** After `.` or `->`. */
    protected fun member(from: Int): Boolean =
        from > begin && (text[from - 1] == '.' || (text[from - 1] == '>' && from - 1 > begin && text[from - 2] == '-'))

    /** Brackets and separators are punctuation, other signs operators. */
    protected fun signKind(char: Char): Int = when (char) {
        '(', ')', '[', ']', '{', '}', '.', ',', ';', ':' -> Token.PUNCTUATION
        '=', '+', '-', '*', '/', '%', '<', '>', '&', '|', '!', '?', '~', '^' -> Token.OPERATOR
        else -> Token.PLAIN
    }

    protected fun hash(from: Int, to: Int, bits: Int): Int {
        var hash = 7
        for (index in from until to) hash = hash * 31 + text[index].code
        return (hash xor (hash ushr 15)) and ((1 shl bits) - 1)
    }

    companion object {
        fun isDigit(char: Char): Boolean = char in '0'..'9'
        fun isLetter(char: Char): Boolean = char in 'a'..'z' || char in 'A'..'Z' || char == '_' || (char > '\u007f' && char.isLetter())
        fun isWord(char: Char): Boolean = isLetter(char) || isDigit(char)
        fun isSpace(char: Char): Boolean = char == ' ' || char == '\t' || char == '\r'
    }
}
