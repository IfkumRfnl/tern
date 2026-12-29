// What a command's output comes to follows T3 Code packages/shared/src/terminalOutput.ts at a721f863 (MIT, see NOTICE), without
// its colours and its measuring of wide characters. Where an escape ends follows its escapeLength and feed at 2fe9f932, and what
// each sequence does its csi and escape at bd8b92385.
package dev.terncode.feature.thread.sync

/**
 * The output of a command as it comes: a carriage return writes over its line, and the last lines can be gone back to, as
 * progress bars do. One thread at a time.
 */
class CommandOutput {
    private val done = StringBuilder()
    private val live = arrayListOf(StringBuilder())
    private var row = 0
    private var col = 0
    private var rest = ""
    private var saved: Pair<Int, Int>? = null

    /** Earlier output is not here. */
    var isCut = false
        private set

    fun replace(text: String, cut: Boolean) {
        done.setLength(0)
        live.clear()
        live += StringBuilder()
        row = 0
        col = 0
        rest = ""
        saved = null
        isCut = false
        append(text, cut)
    }

    fun append(text: String, cut: Boolean) {
        isCut = isCut || cut
        val s = withoutC1(rest + text)
        rest = ""
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == ESC) {
                val end = endOfEscape(s, i)
                if (end < 0) {
                    // It goes on in the next piece. One too long is dropped; a string keeps hiding what follows until it ends.
                    rest = when {
                        s.length - i <= LONGEST_ESCAPE -> s.substring(i)
                        s[i + 1] in STRINGS -> s.substring(i, i + 2) + if (s.endsWith(ESC)) "$ESC" else ""
                        else -> ""
                    }
                    break
                }
                if (s.getOrNull(i + 1) == '[') csi(s, i + 2, end) else if (end == i + 2) escape(s[i + 1])
                i = end
                continue
            }
            controlOrPut(c)
            i++
        }
        while (live.size > 1 && done.length + live.sumOf { it.length } > MOST && row > 0) {
            scrollOut()
        }
        if (done.length > MOST) {
            val from = done.indexOf("\n", done.length - MOST) + 1
            done.delete(0, if (from > 0) from else done.length - MOST)
            isCut = true
        }
    }

    private fun controlOrPut(c: Char) {
        when {
            c == '\n' -> newLine()
            c == '\r' -> col = 0
            c == '\b' -> if (col > 0) col--
            c == '\t' -> do put(' ') while (col % 8 != 0)
            c >= ' ' && c != '\u007f' && c !in '\u0080'..'\u009f' -> put(c)
        }
    }

    /** A CSI from [from] to [end]: the controls in it act at once (T3's feed); one cancelled before its final byte does nothing. */
    private fun csi(s: String, from: Int, end: Int) {
        val body = StringBuilder()
        for (k in from until end - 1) if (s[k] in INNER_CONTROLS) controlOrPut(s[k]) else body.append(s[k])
        if (end - 1 >= from && s[end - 1] in '@'..'~') control(body.toString(), s[end - 1])
    }

    private fun put(c: Char) {
        val line = live[row]
        // A line without an end, or a cursor sent far away, would fill the phone.
        if (col >= WIDEST) {
            newLine()
            return put(c)
        }
        while (line.length < col) line.append(' ')
        if (col < line.length) line.setCharAt(col, c) else line.append(c)
        col++
    }

    private fun newLine() {
        col = 0
        row++
        if (row < live.size) return
        live += StringBuilder()
        if (live.size > LIVE) scrollOut()
    }

    private fun scrollOut() {
        done.append(live.removeAt(0)).append('\n')
        row--
        saved = saved?.let { (r, c) -> maxOf(0, r - 1) to c }
    }

    private fun moveTo(toRow: Int, toCol: Int) {
        row = toRow.coerceIn(0, LIVE - 1)
        while (live.size <= row) live += StringBuilder()
        col = toCol.coerceIn(0, WIDEST - 1)
    }

    /** The sequences of one letter: a reset, the cursor kept and brought back, and lines up and down. */
    private fun escape(what: Char) {
        when (what) {
            'c' -> {
                done.setLength(0)
                clear()
                saved = null
            }
            '7' -> saved = row to col
            '8' -> saved?.let { (r, c) -> moveTo(r, c) }
            'M' -> if (row > 0) row-- else {
                live.add(0, StringBuilder())
                if (live.size > LIVE || live.last().isEmpty()) live.removeAt(live.lastIndex)
            }
            'E' -> newLine()
            'D' -> col.let { at ->
                newLine()
                col = at
            }
        }
    }

    private fun clear() {
        live.clear()
        live += StringBuilder()
        row = 0
        col = 0
    }

    private fun control(how: String, what: Char) {
        // Private modes, such as "?25l", move nothing.
        if (how.any { it != ';' && it !in '0'..'9' }) return
        val n = how.substringBefore(';').toIntOrNull() ?: 0
        val times = maxOf(1, n)
        val line = live[row]
        when (what) {
            'A' -> moveTo(row - times, col)
            'B', 'e' -> moveTo(row + minOf(times, LIVE), col)
            'C', 'a' -> moveTo(row, col + minOf(times, WIDEST))
            'D' -> moveTo(row, col - times)
            'E' -> moveTo(row + minOf(times, LIVE), 0)
            'F' -> moveTo(row - times, 0)
            'G', '`' -> moveTo(row, times - 1)
            'd' -> moveTo(times - 1, col)
            'H', 'f' -> moveTo(times - 1, maxOf(1, how.substringAfter(';', "1").substringBefore(';').toIntOrNull() ?: 1) - 1)
            'I' -> moveTo(row, (col / TAB + minOf(times, WIDEST)) * TAB)
            'Z' -> moveTo(row, ((col + TAB - 1) / TAB - times) * TAB)
            '@' -> if (col < line.length) line.insert(col, " ".repeat(minOf(times, WIDEST))).setLength(minOf(line.length, WIDEST))
            'P' -> if (col < line.length) line.delete(col, col + minOf(times, WIDEST))
            'X' -> for (i in col until minOf(col + minOf(times, WIDEST), line.length)) line.setCharAt(i, ' ')
            'b' -> repeatLast(line, minOf(times, WIDEST))
            'K' -> erase(line, n)
            'L' -> {
                repeat(minOf(times, LIVE)) { live.add(row, StringBuilder()) }
                while (live.size > LIVE) live.removeAt(live.lastIndex)
                col = 0
            }
            'M' -> {
                repeat(minOf(times, live.size - row)) {
                    live.removeAt(row)
                    live += StringBuilder()
                }
                col = 0
            }
            'S', 'T' -> if (';' !in how) scroll(minOf(times, LIVE), up = what == 'S')
            'J' -> when (n) {
                0 -> {
                    erase(line, 0)
                    while (live.lastIndex > row) live.removeAt(live.lastIndex)
                }
                1 -> {
                    for (i in 0 until row) live[i].setLength(0)
                    erase(line, 1)
                }
                // The screen is cleared: what was on it is not shown again.
                2 -> clear()
                3 -> if (done.isNotEmpty()) {
                    done.setLength(0)
                    isCut = true
                }
            }
            's' -> saved = row to col
            'u' -> saved?.let { (r, c) -> moveTo(r, c) }
        }
    }

    private fun erase(line: StringBuilder, how: Int) {
        when (how) {
            0 -> if (col < line.length) line.setLength(col)
            1 -> for (i in 0 until minOf(col + 1, line.length)) line.setCharAt(i, ' ')
            2 -> line.setLength(0)
        }
    }

    /** What stands before the cursor, again. */
    private fun repeatLast(line: StringBuilder, times: Int) {
        if (col == 0 || col > line.length) return
        val from = if (col > 1 && line[col - 1].isLowSurrogate()) col - 2 else col - 1
        val last = line.substring(from, col)
        repeat(times) { last.forEach(::put) }
    }

    /** The rows move under a cursor that stays; blank ones below it are not kept. */
    private fun scroll(rows: Int, up: Boolean) {
        if (up) repeat(minOf(rows, live.size)) { live.removeAt(0) }
        else {
            repeat(rows) { live.add(0, StringBuilder()) }
            while (live.size > LIVE) live.removeAt(live.lastIndex)
        }
        while (live.size > row + 1 && live.last().isEmpty()) live.removeAt(live.lastIndex)
        moveTo(row, col)
    }

    /** After the escape at [from], or -1 when its end is not here: T3's escapeLength. An end before a control leaves it to act. */
    private fun endOfEscape(s: String, from: Int): Int {
        val kind = s.getOrNull(from + 1) ?: return -1
        when (kind) {
            // A second ESC starts the sequence anew.
            ESC -> return from + 1
            '[' -> for (i in from + 2 until s.length) {
                val c = s[i]
                when {
                    c == ESC -> return i
                    c == CAN || c == SUB || c in '@'..'~' -> return i + 1
                    c.code >= 0x80 -> return pair(s, i)
                }
            }
            in STRINGS -> for (i in from + 2 until s.length) {
                val c = s[i]
                when {
                    kind == ']' && c == '\u0007' -> return i + 1
                    c == CAN || c == SUB || c == '\u009c' -> return i + 1
                    c == '\n' -> return i
                    c == ESC -> return if (i + 1 >= s.length) -1 else if (s[i + 1] == '\\') i + 2 else i
                }
            }
            else -> {
                // Intermediate bytes, NUL padding among them, then one final byte.
                var i = from + 1
                while (i < s.length && (s[i] == '\u0000' || s[i] in ' '..'/')) i++
                if (i >= s.length) return -1
                if (i > from + 1 && s[i] !in '0'..'~') return i
                return pair(s, i)
            }
        }
        return -1
    }

    /** After the character at [at], both halves of a surrogate pair; -1 when the low half has not come yet. */
    private fun pair(s: String, at: Int): Int = when {
        !s[at].isHighSurrogate() -> at + 1
        at + 1 >= s.length -> -1
        s[at + 1].isLowSurrogate() -> at + 2
        else -> at + 1
    }

    /** A C1 introducer stands for ESC and its 7-bit introducer. */
    private fun withoutC1(s: String): String {
        if (s.none { it in C1 }) return s
        return buildString(s.length + 8) { for (c in s) if (c in C1) append(ESC).append(c - 0x40) else append(c) }
    }

    override fun toString(): String = buildString(done.length + live.sumOf { it.length + 1 }) {
        append(done)
        live.forEachIndexed { n, line -> if (n > 0) append('\n'); append(line) }
    }

    private companion object {
        const val ESC = '\u001b'
        const val CAN = '\u0018'
        const val SUB = '\u001a'
        const val STRINGS = "]P_^X"
        const val C1 = "\u0090\u0098\u009b\u009d\u009e\u009f"
        const val INNER_CONTROLS = "\u0000\u0007\b\n\r"
        const val LONGEST_ESCAPE = 64
        const val LIVE = 64
        const val MOST = 64 * 1024
        const val WIDEST = 2_000
        const val TAB = 8
    }
}
