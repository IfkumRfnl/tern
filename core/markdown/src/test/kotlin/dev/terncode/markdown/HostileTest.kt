package dev.terncode.markdown

import kotlin.random.Random
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** Messages made to be slow, deep or large. */
@Timeout(180)
class HostileTest {
    @BeforeEach
    fun strict() { Markdown.onError = { throw AssertionError("not parsed", it) } }

    @AfterEach
    fun lenient() { Markdown.onError = {} }

    private val units = listOf(
        "> ", "- ", "* ", "1. ", "  - a\n", ">", "[", "]", "![", "[a](", "[a](<b", "](", "*a ", "**a ", "*a _b ", "_", "~~a ", "~", "`", "``a`", "`a``", "<", "<a ", "<!--", "<a href=\"",
        "&", "&amp", "\\", "|", "|a", "a|\n", "|-", "[a]: b\n", "[a]\n", "[a][b]", "![a]", "http://a", "www.", "www.a.", "a@", "a@b.", "#", "# a\n", "```\n", "~~~\n", "    a\n", "\t", " ", "\n",
        "\r", "\r\n", "$", "$$\n", "$$ ", "C:\\", "`C:\\", "***", "***a", "a**b", "---\n", "===\n", "<div>\n", "<pre>\n", "- [ ] ", "- a\n\n", "> a\n\n", "\u202E", "\uD800", "a", "a\n", "a ",
        "[a](b) ", "**a** ", "`a` ", "[![a](b)](c)", "<http://a> ", "1) ", "0.", "\"", "('", "[x]: <", "[x]: a \"",
    )

    @Test
    fun `many of anything are parsed in time, with little stack`() {
        val slow = ArrayList<Pair<Long, String>>()
        val thread = Thread(null, {
            for (unit in units) for (length in listOf(15_000, 100_000)) {
                val text = unit.repeat(length / unit.length)
                val before = System.nanoTime()
                View.check(Markdown.parse(text))
                slow += (System.nanoTime() - before) / 1_000_000 to "${unit.replace("\n", "\\n")} x $length"
            }
        }, "small", STACK)
        var failure: Throwable? = null
        thread.setUncaughtExceptionHandler { _, error -> failure = error }
        thread.start()
        thread.join()
        failure?.let { throw it }
        println("slowest of ${slow.size}: " + slow.sortedByDescending { it.first }.take(8).joinToString { "${it.second} ${it.first} ms" })
        for ((ms, what) in slow) assertTrue(ms < 2000, "$what: $ms ms")
    }

    @Test
    fun `and stream to the result of the whole`() {
        for (unit in units) {
            val text = unit.repeat(3000 / unit.length)
            val stream = MarkdownStream()
            for (at in 1..text.length step 97) {
                val part = text.substring(0, at)
                assertEquals(Markdown.parse(part).toList(), stream.update(part).toList(), "${unit.replace("\n", "\\n")} $at")
            }
        }
    }

    @Test
    fun `depth ends, the text is kept`() {
        for (unit in listOf("> ", "- ", "1. ")) {
            val block = Markdown.parse(unit.repeat(5000) + "end").last()
            assertTrue(block.frame.depth <= Limits.BLOCK_DEPTH, "$unit ${block.frame.depth}")
            assertTrue((block as Paragraph).text.text.endsWith("end"))
        }
        val nested = "*a **b ".repeat(150) + "c" + "** x* ".repeat(150)
        val text = (Markdown.parse(nested).single() as Paragraph).text.text
        assertTrue("c" in text)
        // Deep items that go on: lists inside lists, line by line.
        val deep = (0 until 60).joinToString("") { "  ".repeat(it) + "- level $it\n" }
        val stream = MarkdownStream()
        for (at in 1..deep.length step 7) assertEquals(Markdown.parse(deep.substring(0, at)).toList(), stream.update(deep.substring(0, at)).toList())
    }

    @Test
    fun `a paragraph over the limits is kept as plain text`() {
        val long = "**bold** ".repeat(3000)
        val text = (Markdown.parse(long).single() as Paragraph).text
        assertEquals(1, text.runCount)
        assertEquals(long.trim(), text.text)
        val marks = "[".repeat(Limits.INLINE_MARKS + 1)
        assertEquals(marks, (Markdown.parse(marks).single() as Paragraph).text.text)
        val emphasised = "*a* ".repeat(Limits.INLINE_MARKS / 2 + 1)
        assertEquals(emphasised.trim(), (Markdown.parse(emphasised).single() as Paragraph).text.text)
        val under = "**bold** ".repeat(400)
        assertEquals(800, (Markdown.parse(under).single() as Paragraph).text.runCount + 1)
        assertEquals("a b", (Markdown.parse("a\nb").single() as Paragraph).text.text)
        assertEquals("<div>".repeat(5000).length, (Markdown.parse("x " + "<div>".repeat(5000)).single() as Paragraph).text.text.length - 2)
    }

    @Test
    fun `tables cannot grow beyond their cells`() {
        val wide = "|a".repeat(500) + "|\n" + "|-".repeat(500) + "|\n|x|\n"
        assertFalse(Markdown.parse(wide).any { it is TableChunk })
        val most = "|a".repeat(Limits.TABLE_COLUMNS) + "|\n" + "|-".repeat(Limits.TABLE_COLUMNS) + "|\n" + "|x|\n".repeat(20_000)
        val blocks = Markdown.parse(most)
        val rows = blocks.filterIsInstance<TableChunk>().sumOf { it.rows.size }
        assertTrue(rows in 100..Limits.TABLE_CELLS / Limits.TABLE_COLUMNS + 1, "$rows")
        assertTrue(blocks.last() is Paragraph)
        // The limit falls on the same row when the table is streamed.
        val short = "|a".repeat(100) + "|\n" + "|-".repeat(100) + "|\n" + "|x|\n".repeat(230)
        val stream = MarkdownStream()
        for (at in 1..short.length step 11) assertEquals(Markdown.parse(short.substring(0, at)).toList(), stream.update(short.substring(0, at)).toList(), "$at")
    }

    @Test
    fun `a message over the limit is plain, whole and streamed`() {
        val random = Random(1)
        val text = Documents(random).message(Limits.MESSAGE + 60_000) + "\uD83D\uDE00".repeat(5000)
        val whole = Markdown.parse(text)
        assertTrue(whole.isPlain)
        View.check(whole)
        assertTrue(whole.all { (it as Paragraph).text.text.length <= Limits.PLAIN_PIECE + 1 && it.text.text.count { char -> char == '\n' } < Limits.CHUNK_LINES })
        val stream = MarkdownStream()
        assertFalse(stream.update(text.substring(0, Limits.MESSAGE)).isPlain)
        var at = Limits.MESSAGE
        while (at < text.length) {
            at = minOf(text.length, at + 7_000)
            val blocks = stream.update(text.substring(0, at))
            assertTrue(blocks.isPlain)
            if (at == text.length) assertEquals(whole.toList(), blocks.toList())
        }
        assertFalse(stream.update("short").isPlain)
        // Pieces before the last keep their identity.
        val first = stream.update(text).first()
        assertSame(first, stream.update("$text more").first())
    }

    @Test
    fun `an error in the library shows the message as plain text`() {
        Markdown.onError = {}
        assertEquals(null, Markdown.orNull<String> { throw IndexOutOfBoundsException() })
        assertEquals(null, Markdown.orNull<String> { throw StackOverflowError() })
        assertEquals("x", Markdown.orNull { "x" })
    }

    private companion object { const val STACK = 256L * 1024 }
}
