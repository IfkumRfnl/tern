package dev.terncode.design

import dev.terncode.design.components.askedPieces
import dev.terncode.design.text.AskedText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AskedTextTest {
    private fun named(s: String) = AskedText.parts(s).joinToString("") { if (it.named) "<${it.text}>" else it.text }

    @Test fun `what does not draw has a name, everything else is the text itself`() {
        assertEquals("a<\\b\\e>[2K<U+0000>", named("a\b\u001b[2K\u0000"))
        assertEquals("a<U+202E>b<U+200B>", named("a\u202eb\u200b"))
        assertEquals("<U+E0041>x<U+3164>", named("\udb40\udc41x\u3164"))
        for (plain in listOf("", "ls  ", "a\tb\nc", "git commit -m 'café 漢字 שלום'", "\u2764\ufe0f \ud83d\udc69\u200d\ud83d\udcbb 1\ufe0f\u20e3")) assertEquals(plain, named(plain))
    }

    @Test fun `a very long text is cut in the middle and never inside a character`() {
        assertEquals(0, AskedText.of("x".repeat(100_000)).hidden)
        val text = "x".repeat(95_999) + "\ud83d\ude00" + "y".repeat(50_000) + "\ud83d\ude00" + "z".repeat(3_999)
        val asked = AskedText.of(text)
        assertEquals(text.length, asked.head.length + asked.hidden + asked.tail.length)
        assertEquals("x".repeat(95_999), asked.head)
        assertEquals("z".repeat(3_999), asked.tail)
    }

    @Test fun `in pieces nothing is lost`() {
        val long = "x".repeat(3_999) + "\ud83d\ude00" + "y".repeat(9_000)
        assertEquals(long, askedPieces(long).joinToString(""))
        assertTrue(askedPieces(long).none { Character.isLowSurrogate(it[0]) })
        val lines = (1..4_000).joinToString("\n") { "line $it" }
        assertEquals(lines, askedPieces(lines).joinToString("\n"))
    }
}
