package dev.terncode.feature.terminal.vt

/** How a cell looks. Colours: [DEFAULT], 0 to 255 of the palette, or [RGB] with 24 bits. */
internal object Look {
    const val DEFAULT = -1
    const val RGB = 0x1000000

    const val BOLD = 1
    const val FAINT = 2
    const val ITALIC = 4
    const val UNDERLINE = 8
    const val BLINK = 16
    const val INVERSE = 32
    const val HIDDEN = 64
    const val STRIKE = 128

    /** The left half of a wide character; the cell right of it is its [TAIL]. */
    const val WIDE = 256
    const val TAIL = 512
}

/** One row of cells. [wrapped]: its line goes on in the next row. */
internal class Row(val cols: Int) {
    val code = IntArray(cols)
    val fg = IntArray(cols) { Look.DEFAULT }
    val bg = IntArray(cols) { Look.DEFAULT }
    val look = IntArray(cols)
    var wrapped = false

    /** What stands on a base character: accents, joiners. */
    private var marks: HashMap<Int, String>? = null

    fun mark(col: Int): String? = marks?.get(col)

    fun addMark(col: Int, text: String) {
        val m = marks ?: HashMap<Int, String>().also { marks = it }
        val before = m[col].orEmpty()
        if (before.length < MOST_MARKS) m[col] = before + text
    }

    fun set(col: Int, c: Int, f: Int, b: Int, l: Int) {
        code[col] = c
        fg[col] = f
        bg[col] = b
        look[col] = l
        marks?.remove(col)
    }

    fun erase(from: Int, to: Int, b: Int) {
        for (i in maxOf(0, from) until minOf(cols, to)) set(i, 0, Look.DEFAULT, b, 0)
        if (to >= cols) wrapped = false
        // A wide character that lost a half is gone.
        if (from in 1 until cols && look[from - 1] and Look.WIDE != 0) set(from - 1, 0, Look.DEFAULT, b, 0)
        if (to in 1 until cols && look[to] and Look.TAIL != 0) set(to, 0, Look.DEFAULT, b, 0)
    }

    fun copy(from: Row, at: Int, to: Int, count: Int) {
        for (i in 0 until count) copyCell(from, at + i, to + i)
    }

    fun copyCell(from: Row, at: Int, to: Int) {
        set(to, from.code[at], from.fg[at], from.bg[at], from.look[at])
        from.mark(at)?.let { addMark(to, it) }
    }

    /** Moves the cells from [at] on by [by] places (left when negative); what is left free is erased. */
    fun shift(at: Int, by: Int, b: Int) {
        if (by > 0) for (i in cols - 1 downTo at + by) copyCell(this, i - by, i)
        if (by < 0) for (i in at until cols + by) copyCell(this, i - by, i)
        if (by > 0) erase(at, minOf(cols, at + by), b) else erase(maxOf(at, cols + by), cols, b)
    }

    /** One past the last cell that shows something. */
    val used: Int
        get() {
            var n = cols
            while (n > 0 && code[n - 1] == 0 && bg[n - 1] == Look.DEFAULT && look[n - 1] == 0) n--
            return n
        }

    fun text(from: Int = 0, to: Int = cols): String = buildString {
        for (i in from until minOf(to, cols)) {
            if (look[i] and Look.TAIL != 0) continue
            appendCodePoint(if (code[i] == 0) ' '.code else code[i])
            mark(i)?.let { append(it) }
        }
    }

    private companion object {
        const val MOST_MARKS = 16
    }
}

/** A grid of rows with a cursor; the main one keeps what scrolled off its top. */
internal class Screen(var cols: Int, var rows: Int, private val most: Int) {
    val lines = ArrayList<Row>().apply { repeat(rows) { add(Row(cols)) } }

    /** How many of [lines] are above the grid. */
    val above: Int get() = lines.size - rows
    var x = 0
    var y = 0

    /** The cursor is past the last column: the next character goes to the next row. */
    var pending = false
    var top = 0
    var bottom = rows - 1

    /** How many rows were dropped since the beginning: what a view holds on to by number stays right. */
    var dropped = 0L
        private set

    operator fun get(row: Int): Row = lines[above + row]

    fun scrollUp(count: Int, b: Int) = repeat(minOf(count, bottom - top + 1)) {
        if (top == 0 && most > 0) {
            // The row that leaves the top is kept.
            lines.add(above + bottom + 1, blank(b))
            if (above > most) {
                lines.removeAt(0)
                dropped++
            }
        } else {
            val first = above
            lines.removeAt(first + top)
            lines.add(first + bottom, blank(b))
        }
    }

    fun scrollDown(count: Int, b: Int) = repeat(minOf(count, bottom - top + 1)) {
        val first = above
        lines.removeAt(first + bottom)
        lines.add(first + top, blank(b))
    }

    fun insertLines(count: Int, b: Int) {
        if (y !in top..bottom) return
        repeat(minOf(count, bottom - y + 1)) {
            val first = above
            lines.removeAt(first + bottom)
            lines.add(first + y, blank(b))
        }
    }

    fun deleteLines(count: Int, b: Int) {
        if (y !in top..bottom) return
        repeat(minOf(count, bottom - y + 1)) {
            val first = above
            lines.removeAt(first + y)
            lines.add(first + bottom, blank(b))
        }
    }

    private fun blank(b: Int) = Row(cols).also { if (b != Look.DEFAULT) it.bg.fill(b) }

    fun clear(b: Int) {
        for (i in 0 until rows) lines[above + i] = blank(b)
    }

    fun clearAbove() {
        val n = above
        lines.subList(0, n).clear()
        dropped += n
    }

    /** Lines that wrapped are wrapped anew ([reflow]), the cursor stays with its character. */
    fun resize(newCols: Int, newRows: Int, reflow: Boolean) {
        if (newCols == cols && newRows == rows) return
        if (newCols != cols) {
            if (reflow) rewrap(newCols) else for (i in lines.indices) lines[i] = fit(lines[i], newCols)
            cols = newCols
        }
        if (newRows < rows) {
            // Empty rows below the cursor go first.
            var less = rows - newRows
            while (less > 0 && lines.size > newRows && above + y < lines.lastIndex && lines.last().used == 0) {
                lines.removeAt(lines.lastIndex)
                rows--
                less--
            }
            val at = above + y
            rows = newRows
            y = at - above
        } else {
            val at = above + y
            rows = newRows
            while (lines.size < rows) lines.add(Row(cols))
            y = at - above
        }
        if (most == 0) while (lines.size > rows) lines.removeAt(0)
        trim()
        y = y.coerceIn(0, rows - 1)
        x = x.coerceIn(0, cols - 1)
        pending = false
        top = 0
        bottom = rows - 1
    }

    private fun trim() {
        while (above > most) {
            lines.removeAt(0)
            dropped++
        }
    }

    private fun fit(row: Row, to: Int): Row {
        val next = Row(to)
        next.copy(row, 0, 0, minOf(to, row.cols))
        if (to < row.cols && next.look[to - 1] and Look.WIDE != 0) next.erase(to - 1, to, Look.DEFAULT)
        return next
    }

    private fun rewrap(to: Int) {
        val out = ArrayList<Row>(lines.size)
        val cursor = above + y
        // Below the cursor and empty: not lines, only room.
        var end = lines.size
        while (end > cursor + 1 && lines[end - 1].used == 0) end--
        var cursorRow = 0
        var cursorCol = 0
        var i = 0
        while (i < end) {
            var row = Row(to)
            var n = 0
            out.add(row)
            while (true) {
                val from = lines[i]
                val isLast = !(from.wrapped && i + 1 < end)
                val length = if (isLast) maxOf(from.used, if (i == cursor) x else 0) else from.cols
                var c = 0
                while (c < length) {
                    // The cursor can stand on the second half of a wide one.
                    val here = if (from.look[c] and Look.WIDE != 0) 2 else 1
                    if (i == cursor && x in c until c + here && from.look[c] and Look.TAIL == 0) {
                        cursorRow = out.lastIndex
                        cursorCol = n
                    }
                    if (from.look[c] and Look.TAIL != 0) {
                        c++
                        continue
                    }
                    val width = if (from.look[c] and Look.WIDE != 0) 2 else 1
                    if (n + width > to) {
                        row.wrapped = true
                        row = Row(to)
                        out.add(row)
                        n = 0
                    }
                    if (width <= to) {
                        row.copyCell(from, c, n)
                        if (width == 2 && c + 1 < from.cols) row.copyCell(from, c + 1, n + 1)
                        n += width
                    }
                    c += width
                }
                if (i == cursor && x >= length) {
                    cursorRow = out.lastIndex
                    cursorCol = minOf(n, to - 1)
                }
                i++
                if (isLast) break
            }
        }
        while (out.size < rows) out.add(Row(to))
        // What is written last stays at the bottom, room stays below the cursor.
        lines.clear()
        lines.addAll(out)
        x = cursorCol
        // What is written below the cursor can have pushed it out of the grid: its place there is the top.
        y = maxOf(0, cursorRow - above)
    }
}
