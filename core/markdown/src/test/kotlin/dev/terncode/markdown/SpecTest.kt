package dev.terncode.markdown

import java.io.File
import org.commonmark.node.AbstractVisitor
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** The examples of the specifications, from fixtures/markdown. The expected trees are read from their own HTML. */
@Timeout(60)
class SpecTest {
    internal class Example(val number: Int, val section: String, val markdown: String, val html: String)

    private val plain = MarkdownOptions(softBreaks = false, math = false, mentions = Mentions.NONE, gfm = false, ownImages = false)
    private val github = MarkdownOptions(softBreaks = false, math = false, mentions = Mentions.NONE, gfm = true, ownImages = false)

    @Test
    fun `the reference library renders every CommonMark example as the specification says`() {
        val parser = Parser.builder().build()
        val renderer = HtmlRenderer.builder().percentEncodeUrls(true).build()
        for (example in commonMark) assertEquals(example.html, renderer.render(parser.parse(example.markdown)), "example ${example.number}")
        assertEquals(652, commonMark.size)
    }

    @Test
    fun `our tree of every CommonMark example is the one in its HTML`() {
        var compared = 0
        val skipped = ArrayList<Int>()
        for (example in commonMark) {
            if (hasHtml(example.markdown) || example.number == LINE_BREAK_REFERENCE) { skipped += example.number; continue }
            compare(example, plain)
            compared++
        }
        println("CommonMark: $compared examples compared, ${skipped.size} with raw HTML checked separately")
        assertTrue(compared > 560)
    }

    @Test
    fun `examples with HTML keep it as text`() {
        for (example in commonMark.filter { hasHtml(it.markdown) }) {
            val blocks = Markdown.parse(example.markdown, plain)
            val literals = ArrayList<String>()
            Parser.builder().build().parse(example.markdown).accept(object : AbstractVisitor() {
                override fun visit(node: HtmlBlock) { literals += node.literal }
                override fun visit(node: HtmlInline) { literals += node.literal }
            })
            val ours = blocks.joinToString("\n") { if (it is HtmlText) it.text else if (it is Paragraph) it.text.text else if (it is Heading) it.text.text else "" }
            for (literal in literals) assertTrue(literal in ours, "example ${example.number}: $literal in $ours")
        }
    }

    @Test
    fun `GitHub's extensions change no other CommonMark example`() {
        val changed = commonMark.filter { !hasHtml(it.markdown) && it.number != LINE_BREAK_REFERENCE && HtmlView(it.html).lines != View.of(Markdown.parse(it.markdown, github)) }
        // Written URLs become links with the autolink extension; GFM's own copies of these examples say so too.
        for (example in changed) assertTrue(example.section == "Autolinks", "${example.number} ${example.section}")
        println("CommonMark examples read otherwise with GFM: " + changed.map { it.number })
    }

    @Test
    fun `the GitHub examples`() {
        val wrong = ArrayList<String>()
        var right = 0
        for (example in gfm) {
            if (hasHtml(example.markdown)) continue
            val expected = HtmlView(example.html).lines
            val actual = View.of(Markdown.parse(example.markdown, github))
            if (expected == actual) right++ else wrong += "${example.section} at line ${example.number}\n  spec $expected\n  ours $actual"
        }
        println("GFM extensions: $right of ${right + wrong.size} as in the specification\n" + wrong.joinToString("\n"))
        assertEquals(KNOWN_GFM, wrong.map { it.substringAfter("at line ").substringBefore('\n').toInt() })
    }

    private fun compare(example: Example, options: MarkdownOptions) {
        val blocks = Markdown.parse(example.markdown, options)
        View.check(blocks)
        assertEquals(HtmlView(example.html).lines.joinToString("\n"), View.of(blocks).joinToString("\n"), "example ${example.number}: ${example.markdown}")
    }

    private fun hasHtml(markdown: String): Boolean {
        var found = false
        Parser.builder().build().parse(markdown).accept(object : AbstractVisitor() {
            override fun visit(node: HtmlBlock) { found = true }
            override fun visit(node: HtmlInline) { found = true }
        })
        return found
    }

    internal companion object {
        /**
         * Where the autolink extension reads a written address otherwise: an unmatched `)` inside it, an entity at
         * its end, and an address followed by `-` or `_`, which the specification does not link.
         */
        val KNOWN_GFM = listOf(9266, 9277, 9343)

        /** `&#10;` is a line break in our text; in HTML it is one that is drawn as a space. */
        const val LINE_BREAK_REFERENCE = 39
        val folder = File(checkNotNull(System.getProperty("tern.fixtures.markdown")))

        val commonMark: List<Example> by lazy {
            val text = File(folder, "commonmark-0.31.2.json").readText()
            Regex("""\{\s*"markdown": "((?:[^"\\]|\\.)*)",\s*"html": "((?:[^"\\]|\\.)*)",\s*"example": (\d+),[^}]*?"section": "([^"]*)"""")
                .findAll(text).map { Example(it.groupValues[3].toInt(), it.groupValues[4], json(it.groupValues[1]), json(it.groupValues[2])) }.toList()
        }

        /** The numbers are lines of gfm-spec.txt, its examples of extensions only. */
        val gfm: List<Example> by lazy {
            val lines = File(folder, "gfm-spec.txt").readLines()
            lines.indices.filter { lines[it].matches(Regex("`{32} example (table|disabled|strikethrough|autolink)")) }.map { at ->
                val end = (at until lines.size).first { it > at && lines[it].startsWith("`".repeat(32)) }
                val body = lines.subList(at + 1, end).map { it.replace('→', '\t') }
                val dot = body.indexOf(".")
                Example(at + 1, lines[at].substringAfterLast(' '), body.take(dot).joinToString("") { "$it\n" }, body.drop(dot + 1).joinToString("") { "$it\n" })
            }
        }

        fun json(text: String): String = Regex("""\\(u[0-9a-fA-F]{4}|.)""").replace(text) {
            when (val code = it.groupValues[1]) {
                "n" -> "\n"
                "t" -> "\t"
                "r" -> "\r"
                else -> if (code.length == 5) code.substring(1).toInt(16).toChar().toString() else code
            }
        }
    }
}
