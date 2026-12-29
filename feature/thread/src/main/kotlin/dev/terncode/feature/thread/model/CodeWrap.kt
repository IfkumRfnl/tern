package dev.terncode.feature.thread.model

/**
 * `white-space: pre-wrap; overflow-wrap: anywhere` for text in cells of one width: where each drawn line starts. Breaks
 * after spaces, and inside a word only when the word alone is too long.
 */
object CodeWrap {
    /** Starts of the drawn lines of [text] from [from] until [to]; the first one is [from]. [columns] is at least 1. */
    fun starts(text: String, from: Int, to: Int, columns: Int): IntArray {
        if (to - from <= columns) return intArrayOf(from)
        var out = IntArray(8)
        var n = 0
        var at = from
        while (true) {
            if (n == out.size) out = out.copyOf(n * 2)
            out[n++] = at
            if (to - at <= columns) return out.copyOf(n)
            at = next(text, at, to, columns)
            if (at >= to) return out.copyOf(n)
        }
    }

    private fun next(text: String, at: Int, to: Int, columns: Int): Int {
        // Spaces at the end of a line hang over its edge.
        var end = at + columns
        if (text[end] == ' ') {
            while (end < to && text[end] == ' ') end++
            return end
        }
        var back = end
        while (back > at && text[back - 1] != ' ') back--
        return if (back > at) back else end
    }

    /** How many lines [text] takes when it is drawn in [columns]. */
    fun count(text: String, columns: Int): Int {
        var lines = 0
        var from = 0
        while (from <= text.length) {
            val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            lines += starts(text, from, end, columns).size
            from = end + 1
        }
        return lines
    }

    /** Every character is one cell wide and drawn left to right, so a place in the line is a column times a width. */
    fun isCells(text: CharSequence): Boolean {
        for (c in text) if (c != '\n' && (c < ' ' || c > '~')) return false
        return true
    }

    /** With tabs as spaces, two columns to a stop (`tab-size: 2`). */
    fun withoutTabs(text: String): String {
        if (text.indexOf('\t') < 0) return text
        val out = StringBuilder(text.length + 16)
        var column = 0
        for (c in text) {
            if (c == '\t') {
                val n = TAB - column % TAB
                repeat(n) { out.append(' ') }
                column += n
            } else {
                out.append(c)
                column = if (c == '\n') 0 else column + 1
            }
        }
        return out.toString()
    }

    private const val TAB = 2
}
