package dev.terncode.feature.terminal.vt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VtTest {
    private val said = StringBuilder()
    private fun vt(cols: Int = 10, rows: Int = 4) = Vt(cols, rows, 100) { said.append(it) }
    private fun Vt.shown() = (0 until rows).map { screen[it].text().trimEnd() }
    private fun Vt.at() = screen.y to screen.x

    @Test
    fun `words wrap, scroll and are kept`() {
        val t = vt()
        t.feed("0123456789")
        assertEquals(0 to 9, t.at())
        t.feed("ab\r\nc\nd")
        assertEquals(listOf("0123456789", "ab", "c", " d"), t.shown())
        t.feed("\r\ne\r\nf")
        assertEquals(listOf("c", " d", "e", "f"), t.shown())
        assertEquals(2, t.screen.above)
        assertTrue(t.screen.lines[0].wrapped)
        assertEquals("0123456789ab\nc", t.text(0, 0, 2, 9))
    }

    @Test
    fun `the cursor goes where it is sent, within the margins`() {
        val t = vt()
        t.feed("\u001b[3;4Hx\u001b[A\u001b[2Dy")
        assertEquals(listOf("", "  y", "   x", ""), t.shown())
        t.feed("\u001b[2;3r\u001b[?6h\u001b[9;1Hz")
        assertEquals("z  x", t.shown()[2])
        t.feed("\u001b[6n")
        assertEquals("\u001b[2;2R", said.toString())
        t.feed("\u001b[?6l\u001b[r\u001b[99;99H")
        assertEquals(3 to 9, t.at())
    }

    @Test
    fun `scrolling in margins leaves the rest alone and keeps nothing`() {
        val t = vt()
        t.feed("a\r\nb\r\nc\r\nd\u001b[2;3r\u001b[3;1H\nX")
        assertEquals(listOf("a", "c", "X", "d"), t.shown())
        assertEquals(0, t.screen.above)
        t.feed("\u001b[2;1H\u001bM")
        assertEquals(listOf("a", "", "c", "d"), t.shown())
        t.feed("\u001b[2;1H\u001b[M")
        assertEquals(listOf("a", "c", "", "d"), t.shown())
        t.feed("\u001b[L")
        assertEquals(listOf("a", "", "c", "d"), t.shown())
    }

    @Test
    fun `erase, insert and delete`() {
        val t = vt()
        t.feed("0123456789\u001b[1;4H\u001b[2P")
        assertEquals("01256789", t.shown()[0])
        t.feed("\u001b[2@")
        assertEquals("012  56789", t.shown()[0])
        t.feed("\u001b[3X\u001b[1K")
        assertEquals("      6789", t.shown()[0])
        t.feed("\u001b[K")
        assertEquals("", t.shown()[0])
        t.feed("x\r\ny\u001b[2J")
        assertEquals(listOf("", "", "", ""), t.shown())
    }

    @Test
    fun `looks and colours`() {
        val t = vt(40)
        t.feed("\u001b[1;4;31;48;5;200mA\u001b[22;24;38;2;1;2;3;49mB\u001b[38:2::4:5:6mC\u001b[4:3mD\u001b[4:0;38:5:9mE\u001b[mF")
        val r = t.screen[0]
        assertEquals(Look.BOLD or Look.UNDERLINE, r.look[0])
        assertEquals(1 to 200, r.fg[0] to r.bg[0])
        assertEquals(Look.RGB or 0x010203, r.fg[1])
        assertEquals(Look.DEFAULT, r.bg[1])
        assertEquals(0, r.look[1])
        assertEquals(Look.RGB or 0x040506, r.fg[2])
        assertEquals(Look.UNDERLINE, r.look[3])
        assertEquals(0 to 9, r.look[4] to r.fg[4])
        assertEquals(Look.DEFAULT, r.fg[5])
        // Cut short: nothing is taken for a colour.
        t.feed("\u001b[38;2;1m\u001b[38;5mG")
        assertEquals(Look.DEFAULT, r.fg[6])
    }

    @Test
    fun `wide characters and marks`() {
        val t = vt(5)
        t.feed("a漢é")
        assertEquals("a漢é", t.shown()[0])
        assertTrue(t.screen[0].look[1] and Look.WIDE != 0)
        assertTrue(t.screen[0].look[2] and Look.TAIL != 0)
        // No room for a whole one: it goes to the next row.
        t.feed("漢")
        assertEquals("漢", t.shown()[1])
        assertTrue(t.screen[0].wrapped)
        // Written over a half: the other half is gone.
        t.feed("\u001b[1;3HX")
        assertEquals("a Xé", t.shown()[0])
        t.feed("\u001b[3;1H😀|")
        assertEquals("😀|", t.shown()[2])
        assertEquals(2 to 3, t.at())
    }

    @Test
    fun `the other screen comes and goes`() {
        val t = vt()
        t.feed("main\u001b[?1049h\u001b[Hother")
        assertTrue(t.isAlternate)
        assertEquals("other", t.shown()[0])
        t.feed("\u001b[?1049l!")
        assertFalse(t.isAlternate)
        assertEquals("main!", t.shown()[0])
    }

    @Test
    fun `modes and what is answered`() {
        val t = vt()
        t.feed("\u001b[?1;25;1002;1006;2004h\u001b[?25l")
        assertTrue(t.keysOfApp && t.bracketed && t.mouseSgr)
        assertFalse(t.isCursorShown)
        assertEquals(Mouse.Drag, t.mouse)
        t.feed("\u001b[c\u001b[?2004\$p\u001b[?99\$p\u001b[5n\u001b]11;?\u0007")
        assertEquals("\u001b[?62;22c\u001b[?2004;1\$y\u001b[?99;0\$y\u001b[0n\u001b]11;rgb:00/00/00\u001b\\", said.toString())
        t.feed("\u001b]0;A title\u001b\\x\u001b]52;c;secret\u0007y")
        assertEquals("A title", t.title)
        assertEquals("xy", t.shown()[0])
    }

    @Test
    fun `sequences in pieces, broken ones, and what is not meant for the screen`() {
        val t = vt()
        for (c in "\u001b[3") t.feed(c.toString())
        t.feed("1mr\u001bPq secret \u001b\\\u001b_also\u001b\\\u001b[1\u0018ok")
        assertEquals("rok", t.shown()[0])
        assertEquals(1, t.screen[0].fg[0])
        t.feed("\uD83D")
        t.feed("\uDE00")
        assertEquals("rok😀", t.shown()[0])
        t.feed("\u001b[99999999999999999;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;;1Hz")
        assertEquals("z", t.shown()[3])
    }

    @Test
    fun `lines drawn with letters, repeats and tabs`() {
        val t = vt(20)
        t.feed("\u001b(0lqk\u001b(B-\u001b[3b\r\n\tT")
        assertEquals("┌─┐----", t.shown()[0])
        assertEquals("        T", t.shown()[1])
    }

    @Test
    fun `wrapped lines are wrapped anew and the cursor stays with its character`() {
        val t = vt(10, 4)
        t.feed("0123456789abcdef\r\nshort\r\n$ ")
        t.resize(6, 4)
        assertEquals(listOf("6789ab", "cdef", "short", "$"), t.shown())
        assertEquals(3 to 2, t.at())
        t.resize(20, 4)
        assertEquals(listOf("0123456789abcdef", "short", "$", ""), t.shown())
        assertEquals(2 to 2, t.at())
        t.feed("ls")
        assertEquals("$ ls", t.shown()[2])
        t.resize(20, 2)
        assertEquals(listOf("short", "$ ls"), t.shown())
        assertEquals(1 to 4, t.at())
        t.resize(20, 4)
        assertEquals(listOf("0123456789abcdef", "short", "$ ls", ""), t.shown())
    }

    @Test
    fun `what scrolled off is bounded, and can be dropped`() {
        val t = vt()
        repeat(300) { t.feed("line $it\r\n") }
        assertEquals(100, t.screen.above)
        assertEquals(197, t.screen.dropped)
        t.feed("\u001b[3J")
        assertEquals(0, t.screen.above)
        assertEquals("line 299", t.shown()[2])
    }

    @Test
    fun `noise does not break it`() {
        val random = java.util.Random(7)
        val pieces = listOf("\u001b[", "\u001b]", "\u001b", "m", "H", "J", "K", ";", "5", "99", "?", "h", "l", "r", "漢", "é", "\uD83D", "\uDE00", "\n", "\r", "\t", "\b", "x", "\u001b[?1049h", "\u001b[?1049l", "@", "P", "L", "M", "S", "T", "́", "b")
        val t = vt(7, 5)
        repeat(60_000) {
            t.feed(pieces[random.nextInt(pieces.size)])
            if (it % 997 == 0) t.resize(1 + random.nextInt(30), 1 + random.nextInt(20))
        }
        assertEquals(t.rows, t.screen.rows)
        assertTrue(t.screen.x in 0 until t.cols && t.screen.y in 0 until t.rows)
        assertTrue(t.screen.lines.all { it.cols == t.cols })
    }
}
