package dev.terncode.markdown

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** Parsing the tail against parsing the whole. More cases: -Dtern.cases=100000 -Dtern.seed=7. */
@Timeout(240)
class StreamTest {
    @BeforeEach
    fun strict() { Markdown.onError = { throw AssertionError("not parsed", it) } }

    @AfterEach
    fun lenient() { Markdown.onError = {} }

    private val cases = Integer.getInteger("tern.cases", 6000)
    private val seed = Integer.getInteger("tern.seed", 1)
    private val options = MarkdownOptions(mentions = Mentions(listOf("skill"), listOf("model:a/b")))

    @Test
    fun `cut anywhere, the result is that of the whole`() {
        var restarted = 0
        for (case in 0 until cases) {
            val random = Random(seed * 1_000_003 + case)
            val text = Documents(random).awkward()
            val stream = MarkdownStream(options)
            var at = 0
            while (at < text.length) {
                at = minOf(text.length, at + if (random.nextInt(3) == 0) 1 else 1 + random.nextInt(24))
                val part = text.substring(0, at)
                val blocks = try { stream.update(part) } catch (error: AssertionError) { throw AssertionError("case $case seed $seed: ${quote(part)}", error) }
                same(Markdown.parse(part, options), blocks) { "case $case seed $seed cut at $at: ${quote(part)}" }
                View.check(blocks)
                assertFalse(blocks.isPlain)
                if (blocks.doneCount > 0) restarted++
            }
        }
        println("$cases awkward documents, $restarted updates did not start at the beginning")
        assertTrue(restarted > cases)
    }

    @Test
    fun `cut after every character`() {
        for (case in 0 until cases / 60) {
            val text = Documents(Random(seed * 77_003 + case)).awkward(5)
            val stream = MarkdownStream(options)
            for (at in 1..text.length) {
                val part = text.substring(0, at)
                same(Markdown.parse(part, options), stream.update(part)) { "case $case seed $seed cut at $at: ${quote(part)}" }
            }
        }
    }

    @Test
    fun `every specification example, character by character`() {
        val file = java.io.File(System.getProperty("tern.fixtures.markdown"), "commonmark-0.31.2.json").readText()
        val examples = Regex("\"markdown\": \"((?:[^\"\\\\]|\\\\.)*)\"").findAll(file).map { SpecTest.json(it.groupValues[1]) }.toList()
        // Alone, and after one another, where one example's end meets the next one's start.
        for (text in examples + examples.chunked(3) { it.joinToString("") } + examples.chunked(3) { it.joinToString("\n") }) {
            val stream = MarkdownStream()
            for (at in 1..text.length step if (text.length > 400) 3 else 1) {
                val part = text.substring(0, at)
                same(Markdown.parse(part), stream.update(part)) { "cut at $at: ${quote(part)}" }
            }
        }
    }

    @Test
    fun `the first line of a chunk is not decided before it ends`() {
        val lines = Limits.CHUNK_LINES
        val fences = listOf("```\n" + "x\n".repeat(lines) + "```\nend\n", "> ```\n" + "> x\n".repeat(lines) + "> ```\n> end\n", "```\n" + "x\n".repeat(2 * lines) + "``` \n# end\n")
        val tables = listOf("- end\n", "# end\n", "end\n", "\nend\n", "|\nend\n", "> end\n").map { "| a |\n|---|\n" + "| x |\n".repeat(lines) + it }
        for (text in fences + tables) {
            val stream = MarkdownStream()
            for (at in 1..text.length) {
                val part = text.substring(0, at)
                same(Markdown.parse(part), stream.update(part)) { "cut at $at: ${quote(part)}" }
            }
        }
    }

    @Test
    fun `sensible messages, with the list indexes that did not change kept`() {
        for (case in 0 until 12) {
            val random = Random(seed * 31 + case)
            val text = Documents(random).message(6_000)
            val stream = MarkdownStream()
            var before: List<Block> = emptyList()
            var at = 0
            while (at < text.length) {
                at = minOf(text.length, at + 1 + random.nextInt(60))
                val blocks = stream.update(text.substring(0, at))
                same(Markdown.parse(text.substring(0, at)), blocks) { "case $case cut at $at" }
                for (index in 0 until minOf(blocks.firstChanged, before.size)) assertSame(before[index], blocks[index])
                if (blocks.firstChanged < minOf(before.size, blocks.size)) assertTrue(before[blocks.firstChanged] != blocks[blocks.firstChanged])
                before = blocks.toList()
            }
            // Everything but the last leaf is done at the end.
            assertTrue(stream.blocks.size - stream.blocks.doneCount <= 2, "${stream.blocks.size} ${stream.blocks.doneCount}")
        }
    }

    @Test
    fun `keys stay while text is added`() {
        for (case in 0 until 12) {
            val text = Documents(Random(case)).message(4_000)
            val stream = MarkdownStream()
            val kinds = HashMap<Long, Class<*>>()
            var at = 0
            while (at < text.length) {
                at = minOf(text.length, at + 17)
                for (block in stream.update(text.substring(0, at)).dropLast(1)) {
                    val old = kinds.put(block.key, block.javaClass)
                    assertTrue(old == null || old == block.javaClass, "key ${block.key} changed from $old to $block")
                }
            }
            assertEquals(stream.blocks.map { it.key }.toSet(), kinds.keys + stream.blocks.last().key)
        }
    }

    @Test
    fun `lists that were handed out do not change`() {
        val text = Documents(Random(5)).message(5_000) + "\n\n[late] text\n\nmore [late]\n\nend\n\n[late]: /x\n\nand on\n"
        val stream = MarkdownStream()
        val given = ArrayList<Pair<List<Block>, List<Block>>>()
        for (at in text.indices step 23) stream.update(text.substring(0, at + 1)).let { given += it to it.toList() }
        stream.update("something else")
        for ((list, copy) in given) for (index in copy.indices) assertSame(copy[index], list[index])
    }

    @Test
    fun `a definition that comes late changes only the blocks that use it`() {
        val stream = MarkdownStream()
        val start = "one\n\nsee [it] here\n\nthree\n\nfour\n\n"
        val before = stream.update(start + "five")
        assertEquals("see [it] here", View.text((before[1] as Paragraph).text))
        val during = stream.update(start + "[it]: https://ex")
        assertEquals("see {a(https://ex):it} here", View.text((during[1] as Paragraph).text))
        val after = stream.update(start + "[it]: https://example.com\n\nlast")
        assertEquals("see {a(https://example.com):it} here", View.text((after[1] as Paragraph).text))
        for (index in listOf(0, 2, 3)) assertSame(before[index], after[index])
        assertSame(after[1], stream.update(start + "[it]: https://example.com\n\nlast words\n\n[it]: /no")[1])
    }

    @Test
    fun `text that does not continue is parsed anew, and equal blocks keep their identity`() {
        val stream = MarkdownStream()
        val first = stream.update("one\n\ntwo\n\nthree")
        val second = stream.update("one\n\ntwo!\n\nthree")
        assertSame(first[0], second[0])
        assertEquals(1, second.firstChanged)
        assertEquals(Markdown.parse("one\n\ntwo!\n\nthree").toList(), second.toList())
        assertEquals(0, stream.update("").size)
        assertEquals(listOf("p x"), View.of(stream.update("x")))
        val known = stream.update("x y", same = 1)
        assertEquals(listOf("p x y"), View.of(known))
        assertSame(known, stream.update("x y"))
    }

    @Test
    fun `a long fence, table, list and quote go on from their last part`() {
        val shapes = listOf(
            "```kotlin\n" to "val x = 1\n",
            "> ```\n" to "> val x = 1\n",
            "1. a\n\n   ~~~\n" to "   val x = 1\n",
            "| a | b |\n|---|---|\n" to "| 1 | 2 |\n",
            "- x\n  - y\n\n    | a |\n    |---|\n" to "    | 1 |\n",
            "" to "- item\n",
            "3. x\n" to "4. item\n\n",
            "- a\n" to "  - nested\n",
            "> a\n>\n" to "> b\n>\n",
        )
        for ((head, line) in shapes) {
            val stream = MarkdownStream()
            val text = StringBuilder(head)
            repeat(400) {
                text.append(line)
                val blocks = stream.update(text.toString())
                if (it % 37 == 0 || it > 395) same(Markdown.parse(text.toString()), blocks) { "$head$line after $it" }
            }
            val blocks = stream.blocks
            val chunked = blocks.last() is CodeChunk || blocks.last() is TableChunk
            assertTrue(blocks.size - blocks.doneCount <= 1, "$head$line: ${blocks.size - blocks.doneCount} of ${blocks.size} parsed again")
            assertTrue(blocks.size in (if (chunked) 10..13 else 400..402), "$head$line ${blocks.size}")
        }
    }

    private fun same(expected: List<Block>, actual: List<Block>, message: () -> String) {
        if (expected == actual) return
        val at = expected.indices.firstOrNull { it >= actual.size || expected[it] != actual[it] } ?: expected.size
        val text = "\nwhole ${View.of(expected)}\ntail  ${View.of(actual)}\nfirst difference at $at: " +
            "${expected.getOrNull(at)} gap ${expected.getOrNull(at)?.gap}, ${actual.getOrNull(at)} gap ${actual.getOrNull(at)?.gap}"
        throw AssertionError(message() + text)
    }

    private fun quote(text: String) = text.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
}
