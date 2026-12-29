package dev.terncode.feature.terminal.vt

enum class Mouse { Off, Press, Drag, All }

/**
 * A terminal as xterm defines it, from the sequences programs use. Not thread-safe: its owner feeds and reads it under one
 * lock. [reply] gets answers to what programs ask.
 */
internal class Vt(cols: Int, rows: Int, scrollback: Int = SCROLLBACK, private val reply: (String) -> Unit = {}) {
    private val main = Screen(cols, rows, scrollback)
    private val other = Screen(cols, rows, 0)
    var screen: Screen = main
        private set
    val isAlternate: Boolean get() = screen === other
    val cols: Int get() = screen.cols
    val rows: Int get() = screen.rows

    // The pen
    private var fg = Look.DEFAULT
    private var bg = Look.DEFAULT
    private var look = 0
    private var isLine0 = false
    private var isLine1 = false
    private var shifted = false
    private var last = 0

    // Modes
    var isCursorShown = true
        private set
    var keysOfApp = false
        private set
    var bracketed = false
        private set
    var mouse = Mouse.Off
        private set
    var mouseSgr = false
        private set
    var focusWanted = false
        private set
    var isInverse = false
        private set

    /** 0 a block, 1 an underline, 2 a bar. */
    var cursorShape = 0
        private set
    private var insert = false
    private var origin = false
    private var wraps = true
    private var newLine = false
    var title = ""
        private set
    private var tabs = tabsOf(cols)

    /** Changes with every change of what is seen. */
    var version = 0L
        private set
    var bells = 0
        private set

    private class Saved(val x: Int, val y: Int, val fg: Int, val bg: Int, val look: Int, val origin: Boolean, val l0: Boolean, val l1: Boolean, val shifted: Boolean)

    private var savedMain: Saved? = null
    private var savedOther: Saved? = null

    // The parser
    private enum class In { Ground, Escape, EscapeMore, Csi, Osc, Dcs, Text }

    private var state = In.Ground
    private val params = IntArray(MOST_PARAMS)

    /** Whether a parameter is joined to the one before by a colon. */
    private val joined = BooleanArray(MOST_PARAMS)
    private var count = 0
    private var mark = '\u0000'
    private var middle = '\u0000'
    private val osc = StringBuilder()
    private var high = '\u0000'

    fun feed(text: CharSequence) {
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (state == In.Ground && c >= ' ' && c != '\u007f') {
                print(c)
                continue
            }
            high = '\u0000'
            step(c)
        }
        version++
    }

    private fun step(c: Char) {
        when {
            c == '\u001b' -> {
                if (state == In.Osc) endOsc()
                state = In.Escape
                middle = '\u0000'
                return
            }
            c == '\u0018' || c == '\u001a' -> {
                state = In.Ground
                return
            }
        }
        when (state) {
            In.Ground -> control(c)
            In.Escape -> escape(c)
            In.EscapeMore -> if (c < ' ') control(c) else if (c >= '0') {
                state = In.Ground
                escapeMore(c)
            }
            In.Csi -> csiStep(c)
            In.Osc -> if (c == '\u0007') endOsc() else if (osc.length < MOST_OSC) osc.append(c)
            In.Dcs, In.Text -> if (c == '\u0007') state = In.Ground
        }
    }

    private fun control(c: Char) {
        val s = screen
        when (c) {
            '\u0007' -> bells++
            '\b' -> {
                if (s.x > 0) s.x--
                s.pending = false
            }
            '\t' -> tab(1)
            '\n', '\u000b', '\u000c' -> {
                feedLine()
                if (newLine) s.x = 0
            }
            '\r' -> {
                s.x = 0
                s.pending = false
            }
            '\u000e' -> shifted = true
            '\u000f' -> shifted = false
        }
    }

    private fun tab(n: Int) {
        val s = screen
        repeat(n) {
            var x = s.x + 1
            while (x < s.cols - 1 && !tabs[x]) x++
            s.x = minOf(x, s.cols - 1)
        }
        s.pending = false
    }

    private fun tabBack(n: Int) {
        val s = screen
        repeat(n) {
            var x = s.x - 1
            while (x > 0 && !tabs[x]) x--
            s.x = maxOf(0, x)
        }
        s.pending = false
    }

    private fun feedLine() {
        val s = screen
        s.pending = false
        if (s.y == s.bottom) s.scrollUp(1, bg) else if (s.y < s.rows - 1) s.y++
    }

    private fun print(c: Char) {
        if (c.isHighSurrogate()) {
            high = c
            return
        }
        var code = c.code
        if (c.isLowSurrogate()) {
            if (high == '\u0000') return
            code = Character.toCodePoint(high, c)
        }
        high = '\u0000'
        if (code in 0x80..0x9f) return
        if ((if (shifted) isLine1 else isLine0) && code in 0x60..0x7e) code = LINES[code - 0x60].code
        put(code)
    }

    private fun put(code: Int) {
        val s = screen
        val width = Width.of(code)
        if (width == 0) {
            val x = if (s.pending) s.x else s.x - 1
            if (x < 0) return
            val row = s[s.y]
            val at = if (row.look[x] and Look.TAIL != 0) x - 1 else x
            if (at >= 0 && row.code[at] != 0) row.addMark(at, String(Character.toChars(code)))
            return
        }
        if (s.pending && wraps) {
            s[s.y].wrapped = true
            feedLine()
            s.x = 0
        }
        s.pending = false
        if (width == 2 && s.x == s.cols - 1) {
            if (!wraps || s.cols < 2) return
            s[s.y].wrapped = true
            feedLine()
            s.x = 0
        }
        val row = s[s.y]
        if (insert) row.shift(s.x, width, bg)
        breakWide(row, s.x)
        if (width == 2) breakWide(row, s.x + 1)
        row.set(s.x, code, fg, bg, look or (if (width == 2) Look.WIDE else 0))
        if (width == 2) row.set(s.x + 1, 0, fg, bg, look or Look.TAIL)
        last = code
        if (s.x + width >= s.cols) {
            s.x = s.cols - 1
            s.pending = true
        } else s.x += width
    }

    /** What is written over one half of a wide character takes the other half too. */
    private fun breakWide(row: Row, x: Int) {
        if (row.look[x] and Look.TAIL != 0 && x > 0) row.set(x - 1, 0, Look.DEFAULT, row.bg[x - 1], 0)
        if (row.look[x] and Look.WIDE != 0 && x + 1 < row.cols) row.set(x + 1, 0, Look.DEFAULT, row.bg[x + 1], 0)
    }

    private fun escape(c: Char) {
        val s = screen
        state = In.Ground
        when (c) {
            '[' -> {
                state = In.Csi
                count = 0
                params[0] = -1
                joined.fill(false)
                mark = '\u0000'
                middle = '\u0000'
            }
            ']' -> {
                state = In.Osc
                osc.clear()
            }
            'P' -> state = In.Dcs
            'X', '^', '_' -> state = In.Text
            '7' -> save()
            '8' -> restore()
            'D' -> feedLine()
            'E' -> {
                feedLine()
                s.x = 0
            }
            'H' -> tabs[s.x] = true
            'M' -> {
                s.pending = false
                if (s.y == s.top) s.scrollDown(1, bg) else if (s.y > 0) s.y--
            }
            'Z' -> reply(DA)
            'c' -> reset()
            in ' '..'/' -> {
                middle = c
                state = In.EscapeMore
            }
            else -> if (c < ' ') {
                state = In.Escape
                control(c)
            }
        }
    }

    private fun escapeMore(c: Char) {
        when (middle) {
            '(' -> isLine0 = c == '0'
            ')' -> isLine1 = c == '0'
            '#' -> if (c == '8') for (y in 0 until rows) for (x in 0 until cols) screen[y].set(x, 'E'.code, Look.DEFAULT, Look.DEFAULT, 0)
        }
    }

    private fun csiStep(c: Char) {
        when (c) {
            in '0'..'9' -> if (count < MOST_PARAMS) params[count] = minOf(99_999, maxOf(0, params[count]) * 10 + (c - '0'))
            ';', ':' -> if (count + 1 < MOST_PARAMS) {
                count++
                params[count] = -1
                joined[count] = c == ':'
            }
            '<', '=', '>', '?' -> mark = c
            in ' '..'/' -> middle = c
            in '@'..'~' -> {
                state = In.Ground
                csi(c)
            }
            else -> if (c < ' ') control(c)
        }
    }

    /** The parameter, [or] when it was left out or is zero. */
    private fun p(i: Int, or: Int = 1): Int = if (i > count || params[i] <= 0) or else params[i]

    private fun raw(i: Int): Int = if (i > count || params[i] < 0) 0 else params[i]

    private fun csi(c: Char) {
        if (mark == '?') {
            when (c) {
                'h' -> for (i in 0..count) mode(raw(i), true)
                'l' -> for (i in 0..count) mode(raw(i), false)
                'J' -> eraseScreen(raw(0))
                'K' -> eraseLine(raw(0))
                'n' -> if (raw(0) == 6) reply("\u001b[?${screen.y + 1};${screen.x + 1}R")
                'p' -> if (middle == '$') reply("\u001b[?${raw(0)};${state(raw(0))}\$y")
                'u' -> reply("\u001b[?0u")
            }
            return
        }
        if (mark == '>') {
            if (c == 'c') reply("\u001b[>41;354;0c")
            if (c == 'q') reply("\u001bP>|Tern 1\u001b\\")
            return
        }
        if (mark != '\u0000') return
        if (middle != '\u0000') {
            if (middle == ' ' && c == 'q') cursorShape = when (raw(0)) {
                3, 4 -> 1
                5, 6 -> 2
                else -> 0
            }
            if (middle == '!' && c == 'p') soft()
            if (middle == '$' && c == 'p') reply("\u001b[${raw(0)};${if (raw(0) == 4) (if (insert) 1 else 2) else 0}\$y")
            return
        }
        val s = screen
        val row = s[s.y]
        if (c != 'm' && c != 'b' && c != 'n') s.pending = s.pending && c in "cghlrtsu"
        when (c) {
            '@' -> row.shift(s.x, minOf(p(0), s.cols - s.x), bg)
            'A' -> s.y = maxOf(if (s.y >= s.top) s.top else 0, s.y - p(0))
            'B', 'e' -> s.y = minOf(if (s.y <= s.bottom) s.bottom else s.rows - 1, s.y + p(0))
            'C', 'a' -> s.x = minOf(s.cols - 1, s.x + p(0))
            'D' -> s.x = maxOf(0, s.x - p(0))
            'E' -> {
                s.y = minOf(if (s.y <= s.bottom) s.bottom else s.rows - 1, s.y + p(0))
                s.x = 0
            }
            'F' -> {
                s.y = maxOf(if (s.y >= s.top) s.top else 0, s.y - p(0))
                s.x = 0
            }
            'G', '`' -> s.x = (p(0) - 1).coerceIn(0, s.cols - 1)
            'H', 'f' -> goTo(p(0) - 1, p(1) - 1)
            'I' -> tab(p(0))
            'J' -> eraseScreen(raw(0))
            'K' -> eraseLine(raw(0))
            'L' -> {
                s.insertLines(p(0), bg)
                s.x = 0
            }
            'M' -> {
                s.deleteLines(p(0), bg)
                s.x = 0
            }
            'P' -> row.shift(s.x, -minOf(p(0), s.cols - s.x), bg)
            'S' -> s.scrollUp(p(0), bg)
            'T' -> if (count == 0) s.scrollDown(p(0), bg)
            'X' -> row.erase(s.x, minOf(s.cols, s.x + p(0)), bg)
            'Z' -> tabBack(p(0))
            'b' -> if (last != 0) repeat(minOf(p(0), s.cols * s.rows)) { put(last) }
            'c' -> reply(DA)
            'd' -> goTo(p(0) - 1, s.x)
            'g' -> if (raw(0) == 3) tabs.fill(false) else if (raw(0) == 0) tabs[s.x] = false
            'h' -> for (i in 0..count) ansi(raw(i), true)
            'l' -> for (i in 0..count) ansi(raw(i), false)
            'm' -> sgr()
            'n' -> if (raw(0) == 5) reply("\u001b[0n") else if (raw(0) == 6) reply("\u001b[${s.y + 1 - (if (origin) s.top else 0)};${s.x + 1}R")
            'r' -> {
                val top = p(0) - 1
                val bottom = minOf(s.rows, p(1, s.rows)) - 1
                if (top < bottom) {
                    s.top = top
                    s.bottom = bottom
                    goTo(0, 0)
                }
            }
            's' -> save()
            'u' -> restore()
            't' -> when (raw(0)) {
                18 -> reply("\u001b[8;${s.rows};${s.cols}t")
                19 -> reply("\u001b[9;${s.rows};${s.cols}t")
            }
        }
    }

    private fun goTo(y: Int, x: Int) {
        val s = screen
        s.y = if (origin) (s.top + y).coerceIn(s.top, s.bottom) else y.coerceIn(0, s.rows - 1)
        s.x = x.coerceIn(0, s.cols - 1)
        s.pending = false
    }

    private fun eraseLine(what: Int) {
        val s = screen
        when (what) {
            0 -> s[s.y].erase(s.x, s.cols, bg)
            1 -> s[s.y].erase(0, s.x + 1, bg)
            2 -> s[s.y].erase(0, s.cols, bg)
        }
    }

    private fun eraseScreen(what: Int) {
        val s = screen
        when (what) {
            0 -> {
                eraseLine(0)
                for (y in s.y + 1 until s.rows) s[y].erase(0, s.cols, bg)
            }
            1 -> {
                for (y in 0 until s.y) s[y].erase(0, s.cols, bg)
                eraseLine(1)
            }
            2 -> s.clear(bg)
            3 -> s.clearAbove()
        }
    }

    private fun ansi(n: Int, on: Boolean) {
        if (n == 4) insert = on
        if (n == 20) newLine = on
    }

    private fun mode(n: Int, on: Boolean) {
        when (n) {
            1 -> keysOfApp = on
            5 -> isInverse = on
            6 -> {
                origin = on
                goTo(0, 0)
            }
            7 -> wraps = on
            25 -> isCursorShown = on
            9 -> mouse = if (on) Mouse.Press else Mouse.Off
            1000 -> mouse = if (on) Mouse.Press else Mouse.Off
            1002 -> mouse = if (on) Mouse.Drag else Mouse.Off
            1003 -> mouse = if (on) Mouse.All else Mouse.Off
            1004 -> focusWanted = on
            1006 -> mouseSgr = on
            2004 -> bracketed = on
            47, 1047 -> alternate(on, clears = n == 1047 && !on)
            1048 -> if (on) save() else restore()
            1049 -> if (on) {
                save()
                alternate(true, clears = true)
            } else {
                alternate(false, clears = false)
                restore()
            }
        }
    }

    /** What DECRQM says of a mode: 1 set, 2 not, 0 unknown. */
    private fun state(n: Int): Int {
        val on = when (n) {
            1 -> keysOfApp
            5 -> isInverse
            6 -> origin
            7 -> wraps
            25 -> isCursorShown
            1000 -> mouse == Mouse.Press
            1002 -> mouse == Mouse.Drag
            1003 -> mouse == Mouse.All
            1004 -> focusWanted
            1006 -> mouseSgr
            2004 -> bracketed
            47, 1047, 1049 -> isAlternate
            else -> return 0
        }
        return if (on) 1 else 2
    }

    private fun alternate(on: Boolean, clears: Boolean) {
        if (clears && (on || isAlternate)) other.clear(if (on) bg else Look.DEFAULT)
        if (on == isAlternate) return
        val from = screen
        screen = if (on) other else main
        screen.x = minOf(from.x, screen.cols - 1)
        screen.y = minOf(from.y, screen.rows - 1)
        screen.pending = false
        screen.top = 0
        screen.bottom = screen.rows - 1
    }

    private fun save() {
        val s = Saved(screen.x, screen.y, fg, bg, look, origin, isLine0, isLine1, shifted)
        if (isAlternate) savedOther = s else savedMain = s
    }

    private fun restore() {
        val s = if (isAlternate) savedOther else savedMain
        fg = s?.fg ?: Look.DEFAULT
        bg = s?.bg ?: Look.DEFAULT
        look = s?.look ?: 0
        origin = s?.origin ?: false
        isLine0 = s?.l0 ?: false
        isLine1 = s?.l1 ?: false
        shifted = s?.shifted ?: false
        screen.x = (s?.x ?: 0).coerceIn(0, screen.cols - 1)
        screen.y = (s?.y ?: 0).coerceIn(0, screen.rows - 1)
        screen.pending = false
    }

    private fun sgr() {
        var i = 0
        while (i <= count) {
            val n = raw(i)
            // Sub-parameters of something this does not know are not attributes of their own.
            val subs = (i + 1..count).takeWhile { joined[it] }.size
            when (n) {
                0 -> {
                    fg = Look.DEFAULT
                    bg = Look.DEFAULT
                    look = 0
                }
                1 -> look = look or Look.BOLD
                2 -> look = look or Look.FAINT
                3 -> look = look or Look.ITALIC
                4 -> look = if (subs > 0 && raw(i + 1) == 0) look and Look.UNDERLINE.inv() else look or Look.UNDERLINE
                5, 6 -> look = look or Look.BLINK
                7 -> look = look or Look.INVERSE
                8 -> look = look or Look.HIDDEN
                9 -> look = look or Look.STRIKE
                21 -> look = look or Look.UNDERLINE
                22 -> look = look and (Look.BOLD or Look.FAINT).inv()
                23 -> look = look and Look.ITALIC.inv()
                24 -> look = look and Look.UNDERLINE.inv()
                25 -> look = look and Look.BLINK.inv()
                27 -> look = look and Look.INVERSE.inv()
                28 -> look = look and Look.HIDDEN.inv()
                29 -> look = look and Look.STRIKE.inv()
                in 30..37 -> fg = n - 30
                39 -> fg = Look.DEFAULT
                in 40..47 -> bg = n - 40
                49 -> bg = Look.DEFAULT
                in 90..97 -> fg = n - 90 + 8
                in 100..107 -> bg = n - 100 + 8
                38, 48, 58 -> {
                    val color: Int
                    if (subs > 0) {
                        color = colorOf(i + 1, subs)
                    } else {
                        val kind = raw(i + 1)
                        val used = if (kind == 5) 2 else if (kind == 2) 4 else 1
                        color = if (i + used > count) NONE else if (kind == 5) raw(i + 2) and 255 else if (kind == 2) rgb(raw(i + 2), raw(i + 3), raw(i + 4)) else NONE
                        i += used
                    }
                    if (color != NONE && n == 38) fg = color
                    if (color != NONE && n == 48) bg = color
                }
            }
            i += subs + 1
        }
    }

    private fun colorOf(at: Int, subs: Int): Int = when (raw(at)) {
        5 -> if (subs >= 2) raw(at + 1) and 255 else NONE
        // 2:r:g:b or 2:space:r:g:b
        2 -> if (subs >= 5) rgb(raw(at + 2), raw(at + 3), raw(at + 4)) else if (subs == 4) rgb(raw(at + 1), raw(at + 2), raw(at + 3)) else NONE
        else -> NONE
    }

    private fun rgb(r: Int, g: Int, b: Int): Int = Look.RGB or ((r and 255) shl 16) or ((g and 255) shl 8) or (b and 255)

    private fun endOsc() {
        state = In.Ground
        val text = osc.toString()
        val number = text.substringBefore(';').toIntOrNull()
        val rest = text.substringAfter(';', "")
        when (number) {
            0, 2 -> title = rest.filter { it >= ' ' }.take(200)
            10 -> if (rest == "?") reply("\u001b]10;${colors.first}\u001b\\")
            11 -> if (rest == "?") reply("\u001b]11;${colors.second}\u001b\\")
        }
        osc.clear()
    }

    /** The text and the ground, as programs are told them: `rgb:ff/ff/ff`. */
    var colors: Pair<String, String> = "rgb:ee/ee/ee" to "rgb:00/00/00"

    private fun soft() {
        isCursorShown = true
        insert = false
        origin = false
        wraps = true
        keysOfApp = false
        fg = Look.DEFAULT
        bg = Look.DEFAULT
        look = 0
        isLine0 = false
        isLine1 = false
        shifted = false
        screen.top = 0
        screen.bottom = screen.rows - 1
    }

    /** As if it had just been opened; what scrolled off is gone too. */
    fun reset() {
        soft()
        alternate(false, clears = true)
        main.clear(Look.DEFAULT)
        main.clearAbove()
        other.clear(Look.DEFAULT)
        for (s in listOf(main, other)) {
            s.x = 0
            s.y = 0
            s.pending = false
        }
        mouse = Mouse.Off
        mouseSgr = false
        bracketed = false
        focusWanted = false
        isInverse = false
        newLine = false
        cursorShape = 0
        savedMain = null
        savedOther = null
        tabs = tabsOf(cols)
        title = ""
        state = In.Ground
        version++
    }

    /** What comes next goes on within a sequence whose beginning was left out: 1 escape, 2 more of it, 3 CSI, 4 DCS, 5 other text, 6 OSC. */
    fun startWithin(kind: Int) {
        state = when (kind) {
            1 -> In.Escape
            2 -> In.EscapeMore
            3 -> In.Csi
            4 -> In.Dcs
            5 -> In.Text
            6 -> In.Osc
            else -> In.Ground
        }
        count = 0
        params[0] = -1
        // Whatever it was: it is not carried out.
        mark = '!'
        osc.clear()
    }

    fun resize(cols: Int, rows: Int) {
        if (cols == this.cols && rows == this.rows) return
        main.resize(cols, rows, reflow = true)
        other.resize(cols, rows, reflow = false)
        tabs = tabsOf(cols)
        version++
    }

    /** What stands between two places, in rows counted from the first that is kept. Wrapped rows are one line. */
    fun text(fromRow: Int, fromCol: Int, toRow: Int, toCol: Int): String = buildString {
        val s = screen
        for (y in maxOf(0, fromRow)..minOf(toRow, s.lines.lastIndex)) {
            val row = s.lines[y]
            val from = if (y == fromRow) fromCol else 0
            val to = minOf(if (y == toRow) toCol + 1 else row.cols, if (row.wrapped) row.cols else maxOf(from, row.used))
            if (from < to) append(row.text(from, to).let { if (row.wrapped) it else it.trimEnd() })
            if (y < toRow && !row.wrapped) append('\n')
        }
    }

    private companion object {
        const val SCROLLBACK = 5_000
        const val MOST_PARAMS = 32
        const val MOST_OSC = 4_096
        const val NONE = -2
        const val DA = "\u001b[?62;22c"
        const val LINES = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"

        fun tabsOf(cols: Int) = BooleanArray(cols) { it % 8 == 0 }
    }
}
