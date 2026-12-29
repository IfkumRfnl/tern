// Follows T3 Code packages/shared/src/composerContextReferences.ts (isInsideMarkdownCode, codeRanges with inline and unclosed)
// at 2fe9f932 (MIT, see NOTICE). T3 parses with remark; this is a scanner for the two kinds of code it looks for: fenced blocks
// (a fence still being typed runs to the end, the caret included) and inline code spans.
package dev.terncode.feature.composer.search

/** Completion stays out of Markdown code: no menu opens for a `#`, `@`, `/` or `$` typed inside it (#47161). */
fun isInsideMarkdownCode(text: CharSequence, cursor: Int): Boolean {
    if (!text.contains('`') && !text.contains("~~~")) return false
    return codeRanges(text).any { (start, end) -> start < cursor && cursor < end }
}

/** Fenced blocks, then the inline spans of the text between them. */
internal fun codeRanges(text: CharSequence): List<Pair<Int, Int>> {
    val out = ArrayList<Pair<Int, Int>>()
    var lineStart = 0
    var plainFrom = 0
    while (lineStart <= text.length) {
        val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
        val opener = fenceAt(text, lineStart, lineEnd)
        if (opener == null) {
            lineStart = lineEnd + 1
            continue
        }
        inline(text, plainFrom, lineStart, out)
        var at = lineEnd + 1
        var end = -1
        while (at <= text.length) {
            val e = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            if (closes(text, at, e, opener)) {
                end = e
                break
            }
            at = e + 1
        }
        if (end < 0) {
            out += lineStart to text.length + 1
            return out
        }
        out += lineStart to end
        plainFrom = end
        lineStart = end + 1
    }
    inline(text, plainFrom, text.length, out)
    return out
}

/** The opener's mark (``` or ~~~, three or more) of a line that opens a fence: up to three spaces and quote marks before it. */
private fun fenceAt(text: CharSequence, from: Int, to: Int): String? {
    var i = from
    while (i < to && (text[i] == ' ' || text[i] == '>' || text[i] == '\t') && i - from < 8) i++
    if (i >= to || (text[i] != '`' && text[i] != '~')) return null
    val mark = text[i]
    var n = i
    while (n < to && text[n] == mark) n++
    if (n - i < 3) return null
    // A backtick fence's info string has no backtick.
    if (mark == '`' && (n until to).any { text[it] == '`' }) return null
    return mark.toString().repeat(n - i)
}

private fun closes(text: CharSequence, from: Int, to: Int, opener: String): Boolean {
    var i = from
    while (i < to && (text[i] == ' ' || text[i] == '>' || text[i] == '\t')) i++
    var n = i
    while (n < to && text[n] == opener[0]) n++
    if (n - i < opener.length) return false
    return (n until to).all { text[it] == ' ' || text[it] == '\t' || text[it] == '\r' }
}

/** Code spans: a run of backticks up to the next run of the same length. */
private fun inline(text: CharSequence, from: Int, to: Int, out: MutableList<Pair<Int, Int>>) {
    var i = from
    while (i < to) {
        if (text[i] != '`') {
            i++
            continue
        }
        var n = i
        while (n < to && text[n] == '`') n++
        val size = n - i
        var j = n
        var close = -1
        while (j < to) {
            if (text[j] != '`') {
                j++
                continue
            }
            var k = j
            while (k < to && text[k] == '`') k++
            if (k - j == size) {
                close = k
                break
            }
            j = k
        }
        if (close < 0) {
            i = n
            continue
        }
        out += i to close
        i = close
    }
}

/** T3's `detectComposerMenuTrigger`: the word at the cursor asks for a menu, unless it stands in code. */
fun menuTrigger(text: CharSequence, cursor: Int): Trigger? = triggerAt(text, cursor)?.takeIf { !isInsideMarkdownCode(text, cursor) }
