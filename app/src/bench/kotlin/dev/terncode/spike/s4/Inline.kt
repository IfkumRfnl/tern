package dev.terncode.spike.s4

/** Inline markdown: **bold**, `code`, [text](url), soft line breaks. Single pass, no regex. */
internal fun parseInline(raw: String): RichText {
    val sb = StringBuilder(raw.length)
    val spans = SpanList()
    var i = 0
    var bold = -1
    while (i < raw.length) {
        val c = raw[i]
        when {
            c == '*' && i + 1 < raw.length && raw[i + 1] == '*' -> {
                if (bold >= 0) spans.add(bold, sb.length, Span.BOLD)
                bold = if (bold >= 0) -1 else sb.length
                i += 2
            }
            c == '`' -> i = inlineCode(raw, i, sb, spans)
            c == '[' -> i = inlineLink(raw, i, sb, spans)
            else -> {
                sb.append(if (c == '\n') ' ' else c)
                i++
            }
        }
    }
    if (bold >= 0) spans.add(bold, sb.length, Span.BOLD)
    return RichText(sb.toString(), spans.done())
}

private fun inlineCode(raw: String, at: Int, sb: StringBuilder, spans: SpanList): Int {
    val end = raw.indexOf('`', at + 1)
    val stop = if (end < 0) raw.length else end
    val from = sb.length
    sb.append(raw, at + 1, stop)
    spans.add(from, sb.length, Span.CODE)
    return if (end < 0) stop else stop + 1
}

private fun inlineLink(raw: String, at: Int, sb: StringBuilder, spans: SpanList): Int {
    val mid = raw.indexOf("](", at)
    val end = if (mid < 0) -1 else raw.indexOf(')', mid)
    if (end < 0) {
        sb.append('[')
        return at + 1
    }
    val from = sb.length
    sb.append(raw, at + 1, mid)
    spans.add(from, sb.length, Span.LINK)
    return end + 1
}

private val KEYWORDS = setOf(
    "fun", "val", "var", "class", "object", "interface", "return", "if", "else", "when", "for", "while", "in", "is",
    "null", "true", "false", "private", "internal", "override", "suspend", "import", "package", "data", "sealed",
)

/** Line-local lexer, enough token density to make the colouring cost realistic. */
internal fun lexCode(code: String, lang: String): IntArray {
    val out = SpanList()
    if (lang == "diff") lexDiff(code, out) else lexKotlin(code, out)
    return out.done()
}

private fun lexDiff(code: String, out: SpanList) {
    var at = 0
    while (at < code.length) {
        val eol = code.indexOf('\n', at).let { if (it < 0) code.length else it }
        if (code[at] == '+') out.add(at, eol, Span.ADD)
        if (code[at] == '-') out.add(at, eol, Span.DEL)
        at = eol + 1
    }
}

private fun lexKotlin(code: String, out: SpanList) {
    var i = 0
    while (i < code.length) {
        val c = code[i]
        val start = i
        when {
            c == '/' && i + 1 < code.length && code[i + 1] == '/' -> {
                i = code.indexOf('\n', i).let { if (it < 0) code.length else it }
                out.add(start, i, Span.COM)
            }
            c == '"' -> {
                i = stringEnd(code, i + 1)
                out.add(start, i, Span.STR)
            }
            c.isDigit() -> {
                while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '.' || code[i] == '_')) i++
                out.add(start, i, Span.NUM)
            }
            c.isLetter() || c == '_' -> {
                while (i < code.length && (code[i].isLetterOrDigit() || code[i] == '_')) i++
                val call = i < code.length && code[i] == '('
                if (code.substring(start, i) in KEYWORDS) out.add(start, i, Span.KEY)
                else if (call) out.add(start, i, Span.FN)
            }
            else -> i++
        }
    }
}

private fun stringEnd(code: String, from: Int): Int {
    var i = from
    while (i < code.length && code[i] != '"' && code[i] != '\n') i++
    return if (i < code.length && code[i] == '"') i + 1 else i
}
