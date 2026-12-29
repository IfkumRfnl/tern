package dev.terncode.feature.thread

import dev.terncode.feature.thread.sync.CommandOutput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CommandOutputTest {
    private fun of(vararg pieces: String) = CommandOutput().apply { pieces.forEach { append(it, false) } }.toString()

    @Test
    fun `a progress bar writes over its line, colours and titles go`() {
        assertEquals("done 100%\nnext", of("done  10%\r", "done 100%\n", "\u001b[1;32mnext\u001b[0m", "\u001b]0;title\u0007"))
        assertEquals("a\nb", of("a\nx", "\u001b[2K\rb"))
        // An escape cut in two is read whole.
        assertEquals("ok", of("\u001b[3", "1mok"))
    }

    @Test
    fun `a cleared screen is cleared, and the cursor goes where it is sent`() {
        assertEquals("new", of("old\nlines\n", "\u001b[2J\u001b[Hnew"))
        assertEquals("one\nTWO", of("one\ntwo", "\u001b[2;1HTWO"))
    }

    @Test
    fun `a build tool that draws over several lines leaves what a terminal would show`() {
        assertEquals("a\nnew\nb", of("a\nb", "\u001b[1L", "new"), "a line is put in above")
        assertEquals("a\nc\n", of("a\nb\nc", "\u001b[1A\u001b[1M"), "a line is taken out")
        assertEquals("-----", of("-\u001b[4b"), "the last character again")
        assertEquals("ab\n  c", of("ab\u001bDc"), "a line down keeps the column")
        assertEquals("12Z", of("\u001b7old", "\u001b8", "12Z"), "back to the place that was kept")
    }

    @Test
    fun `nothing grows without end`() {
        val out = CommandOutput()
        repeat(200) { out.append("x".repeat(10_000), false) }
        out.append("\u001b[999999C" + "y", false)
        val text = out.toString()
        assertTrue(text.length < 200_000) { "${text.length}" }
        assertTrue(out.isCut)
    }
}
