package dev.terncode.markdown.highlight

/** How a string or a block comment is written. [multi]: it goes over the end of a line. [escapes]: a backslash takes the next character with it. */
internal class Span(val open: String, val close: String, val escapes: Boolean = true, val multi: Boolean = false, val kind: Int = Token.STRING, val nests: Boolean = false)

/**
 * A language of the second tier, in a few lines. What it does not say is not coloured; what it says is
 * right for nearly all code and wrong for some.
 */
internal class Spec(
    /** Comments up to the end of the line. */
    val line: List<String> = emptyList(),
    val spans: List<Span> = emptyList(),
    keywords: String = "",
    constants: String = "",
    types: String = "",
    val caseless: Boolean = false,
    /** What begins a variable: the sign and the name after it are one. */
    val sigils: String = "",
    /** What else is part of a word. */
    val extra: String = "",
    /** `@name`. */
    val marks: String = "",
    /** `#include`, at the start of a line. */
    val directive: Char = '\u0000',
    /** `[section]` at the start of a line. */
    val sections: Boolean = false,
    /** A word before one of these is the name of a property. */
    val keyed: String = "",
    /** Line comments only at the start of a line. */
    val lineAtStart: List<String> = emptyList(),
    /** Names of functions are told by the bracket after them, names of types by their capital. */
    val names: Boolean = true,
    /** Other names are variables and signs are punctuation or operators: in code, not in prose or settings. */
    val variables: Boolean = false,
) {
    private val words = HashMap<String, Int>().apply {
        fun add(all: String, kind: Int): Unit = all.split(' ').forEach { if (it.isNotEmpty()) put(if (caseless) it.lowercase() else it, kind) }
        add(types, Token.TYPE)
        add(constants, Token.CONSTANT)
        add(keywords, Token.KEYWORD)
    }

    /** What can begin a comment or a string: most characters cannot. */
    private val starts = BooleanArray(128).also { all ->
        for (c in line.map { it[0] } + spans.map { it.open[0] }) if (c.code < 128) all[c.code] = true
    }

    fun starts(c: Char): Boolean = c.code < 128 && starts[c.code]

    fun word(word: String): Int? = words[if (caseless) word.lowercase() else word]
}

/** Reads any language that has a [Spec]. State: 0, or 1 + the span that is open, and how deep above bit 8. */
internal class Table(private val spec: Spec) : Lexer() {
    override fun scan(state: Int): Int {
        if (state != 0) {
            // Any number may come: a state of another language is none here.
            val span = spec.spans.getOrNull((state and 0xff) - 1)?.takeIf { it.multi }
            val left = if (span == null) 0 else within(span, at, (state ushr 8).coerceIn(1, DEEPEST))
            if (left > 0) return (minOf(left, DEEPEST) shl 8) or (state and 0xff)
        }
        takeSpace()
        start()?.let { return it }
        while (at < end) {
            if (takeSpace()) continue
            // First: a block comment may begin like one of a line.
            if (!spec.starts(text[at])) {
                one()
                continue
            }
            val open = spec.spans.indexOfFirst { looking(it.open) }
            if (open >= 0) {
                val span = spec.spans[open]
                val left = within(span, at + span.open.length, 1)
                if (left > 0 && span.multi) return (minOf(left, DEEPEST) shl 8) or (open + 1)
            } else if (spec.line.any(::looking)) takeRest(Token.COMMENT)
            else one()
        }
        return 0
    }

    /** What is different at the start of a line. */
    private fun start(): Int? {
        if (at >= end) return 0
        if (spec.lineAtStart.any(::looking)) {
            takeRest(Token.COMMENT)
            return 0
        }
        if (spec.sections && text[at] == '[') {
            takeRest(Token.TAG)
            return 0
        }
        if (spec.directive != '\u0000' && text[at] == spec.directive) take(word(skipSpace(at + 1)), Token.KEYWORD)
        return null
    }

    /** How deep it still is at the end of the line; 0 when it has ended. */
    private fun within(span: Span, from: Int, depth: Int): Int {
        var to = from
        var deep = depth
        while (to < end) {
            if (span.escapes && text[to] == '\\') {
                to += 2
                continue
            }
            if (to + span.close.length <= end && text.startsWith(span.close, to)) {
                to += span.close.length
                if (--deep == 0) {
                    take(to, span.kind)
                    return 0
                }
                continue
            }
            if (span.nests && to + span.open.length <= end && text.startsWith(span.open, to)) {
                deep++
                to += span.open.length
                continue
            }
            to++
        }
        takeRest(span.kind)
        return deep
    }

    private fun word(from: Int): Int {
        var to = from
        while (to < end && (isWord(text[to]) || text[to] in spec.extra)) to++
        return to
    }

    private fun one() {
        val char = text[at]
        if (isDigit(char) || char == '.' && isDigit(peek(1))) return take(skipNumber(at), Token.NUMBER)
        if (char in spec.sigils && (isLetter(peek(1)) || peek(1) == '{')) {
            var to = if (peek(1) == '{') at + 2 else word(at + 1)
            if (peek(1) == '{') {
                val last = minOf(end, at + LONGEST)
                while (to < last && text[to] != '}') to++
                to++
            }
            return take(to, Token.PROPERTY)
        }
        if (char in spec.marks && isLetter(peek(1))) return take(word(at + 1), Token.ATTRIBUTE)
        if (!isLetter(char) && (char !in spec.extra || char.isWhitespace())) return takeOne(if (spec.variables) signKind(char) else Token.PLAIN)
        val to = maxOf(word(at), at + 1)
        val known = spec.word(text.substring(at, to))
        val kind = when {
            known != null -> known
            spec.keyed.isNotEmpty() && skipSpace(to).let { it < end && text[it] in spec.keyed } -> Token.PROPERTY
            spec.names -> nameKind(at, to).let { if (spec.variables || (it != Token.VARIABLE && it != Token.PROPERTY)) it else Token.PLAIN }
            else -> Token.PLAIN
        }
        take(to, kind)
    }

    private companion object {
        const val DEEPEST = 0x3fffff

        /** Of `${name}`. */
        const val LONGEST = 80
    }
}
