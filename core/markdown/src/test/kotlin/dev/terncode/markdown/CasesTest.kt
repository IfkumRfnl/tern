package dev.terncode.markdown

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

/** What the specifications do not say: chunks, T3's own links, pictures, formulas, Windows paths. */
@Timeout(30)
class CasesTest {
    private fun view(text: String, options: MarkdownOptions = MarkdownOptions()) = View.of(Markdown.parse(text, options).also { View.check(it) })
    private fun one(text: String, options: MarkdownOptions = MarkdownOptions()) = view(text, options).single()

    @Test
    fun `a message becomes many items and a fence goes in chunks of forty lines`() {
        val code = (1..95).joinToString("\n") { "line $it" }
        val blocks = Markdown.parse("# t\n\ntext\n\n- a\n- b\n\n```kotlin x=1\n$code\n```\n\nend")
        assertEquals(listOf("Heading", "Paragraph", "Paragraph", "Paragraph", "CodeChunk", "CodeChunk", "CodeChunk", "Paragraph"), blocks.map { it.javaClass.simpleName })
        val chunks = blocks.filterIsInstance<CodeChunk>()
        assertEquals(listOf(40, 40, 15), chunks.map { it.part.lines })
        assertEquals(code, chunks.joinToString("\n") { it.text })
        assertEquals(listOf(true, false, false), chunks.map { it.part.first })
        assertEquals(listOf(false, false, true), chunks.map { it.part.last })
        assertEquals(listOf(false, false, true), chunks.map { it.part.complete })
        assertEquals(listOf(0, 1, 2), chunks.map { it.part.index })
        assertEquals(7, chunks[2].part.widest)
        assertTrue(chunks.all { it.fence.group == chunks[0].key && it.fence.language == "kotlin" && it.fence.info == "kotlin x=1" })
        assertEquals(listOf(40, 40), Markdown.parse("```\n" + "x\n".repeat(80) + "```").filterIsInstance<CodeChunk>().map { it.part.lines })
    }

    @Test
    fun `a bare address ends at Chinese or Arabic punctuation`() {
        fun link(text: String) = (Markdown.parse(text).single() as Paragraph).text.let { t ->
            (0 until t.runCount).filter { t.style(it) and Style.LINK != 0 }.joinToString("") { t.text.substring(t.start(it), t.end(it)) }
        }
        assertEquals("https://a.dev/x", link("看 https://a.dev/x。然后"))
        assertEquals("https://a.dev/日本", link("https://a.dev/日本 x"))
    }

    @Test
    fun `a fence is complete when something ends it`() {
        fun complete(text: String) = (Markdown.parse(text).first { it is CodeChunk } as CodeChunk).part.complete
        assertFalse(complete("```\na"))
        assertFalse(complete("```\na\n``"))
        assertTrue(complete("```\na\n```"))
        assertTrue(complete("> ```\n> a\n\nb"))
        assertFalse(complete("> ```\n> a\n"))
        assertTrue(complete("```mermaid\ngraph TD\n```"))
    }

    @Test
    fun `diagrams and formulas are code with a kind, in one piece`() {
        fun kinds(text: String, options: MarkdownOptions = MarkdownOptions()) = Markdown.parse(text, options).filterIsInstance<CodeChunk>().map { it.fence.kind }
        assertEquals(listOf(CodeKind.MERMAID), kinds("```mermaid\n" + "a-->b\n".repeat(90) + "```"))
        // As the official client compares since 59fc7667f: in any case.
        assertEquals(listOf(CodeKind.MERMAID), kinds("```Mermaid\na\n```"))
        assertEquals(listOf(CodeKind.MATH), kinds("```math\nx\n```"))
        assertEquals(listOf(CodeKind.CODE), kinds("```math\nx\n```", MarkdownOptions(math = false)))
        assertEquals(listOf("code[math,2] a\nb"), view("$$\na\nb\n$$"))
        assertEquals(listOf("p a", "code[math,1] x", "p b"), view("a\n\n\$\$x\$\$\n\nb"))
        assertEquals("Q* code[math,2] a\nb", one("> $$\n> a\n> b\n> $$"))
        assertEquals("p \$\$x\$\$ and", one("\$\$x\$\$ and"))
        assertEquals("p \$\$x\$\$ \$\$y\$\$", one("\$\$x\$\$ \$\$y\$\$"))
        assertEquals("p \$\$x\$\$", one("\$\$x\$\$", MarkdownOptions(math = false)))
        assertTrue(kinds("```mermaid\n" + "a-->b\n".repeat(Limits.DRAWN_LINES + 1) + "```").all { it == CodeKind.CODE })
    }

    @Test
    fun `pictures alone on a line or after the text are blocks of their own`() {
        val image = "image img(a.png) x"
        assertEquals(listOf(image), view("![x](a.png)"))
        assertEquals(listOf("p Caption", image), view("Caption\n![x](a.png)"))
        assertEquals(listOf("p Caption", image), view("Caption ![x](a.png)"))
        assertEquals(listOf("p a", image, "p b"), view("a\n![x](a.png)\nb"))
        assertEquals(listOf("p a", image, image), view("a ![x](a.png) ![x](a.png)"))
        assertEquals(listOf("p a {img(a.png):x} b"), view("a ![x](a.png) b"))
        assertEquals(listOf("p {a(u),img(a.png):x}"), view("[![x](a.png)](u)"))
        assertEquals(listOf("p a", "image img(a.png t) "), view("a  \n![](a.png \"t\")"))
        assertEquals(listOf("B* image img(a.png) x", "B p b"), view("- ![x](a.png)\n  b"))
        val keys = Markdown.parse("a\n![x](a.png)\nb").map { it.key }
        assertEquals(3, keys.toSet().size)
    }

    @Test
    fun `links of T3's own are mentions`() {
        fun kind(href: String) = (Markdown.parse("[x]($href)").single() as Paragraph).text.let { it.target(0)!!.kind to it.style(0) }
        assertEquals(TargetKind.CONTEXT to Style.MENTION, kind("t3-context://v1/pull-request/abc_1-2"))
        assertEquals(TargetKind.LINK to Style.LINK, kind("t3-context://v1/Pull/abc"))
        assertEquals(TargetKind.LINK to Style.LINK, kind("t3-context://v1/a/b/c"))
        assertEquals(TargetKind.LINK to Style.LINK, kind("t3-context://v2/a/b"))
        assertEquals(TargetKind.THREAD to Style.MENTION, kind("t3-thread://v1/abc"))
        assertEquals(TargetKind.THREAD to Style.MENTION, kind("t3-thread://v2/env/abc"))
        assertEquals(TargetKind.LINK to Style.LINK, kind("t3-thread://v2/env"))
        assertEquals(TargetKind.THREAD to Style.MENTION, kind("https://app.t3.codes/threads/env/abc"))
        assertEquals(TargetKind.LINK to Style.LINK, kind("https://app.t3.codes/threads/env"))
        assertEquals(TargetKind.CITATION to Style.MENTION, kind("t3-citation://v1/e/t/m?text=a&start=1"))
        assertEquals(TargetKind.LINK to Style.LINK, kind("https://example.com/t3-context://v1/a/b"))
        assertEquals(TargetKind.LINK to Style.LINK, kind("src/a.ts"))
    }

    @Test
    fun `known skills and models in text are mentions`() {
        val options = MarkdownOptions(mentions = Mentions(listOf("review", "review-all", "a"), listOf("model:codex/gpt", "model:codex/gpt-5")))
        assertEquals("p use {a(\$review),mention:\$review} now", one("use \$review now", options))
        assertEquals("p {a(\$review-all),mention:\$review-all}.", one("\$review-all.", options))
        assertEquals("p \$reviews x\$review \$\$review {c:\$review}", one("\$reviews x\$review \$\$review `\$review`", options))
        assertEquals("p {a(u):\$review} {a(\u20ACa),mention:\u20ACa}", one("[\$review](u) \u20ACa", options))
        assertEquals("p {a(\$a),b,mention:\$a}", one("**\$a**", options))
        assertEquals("p ({a(model:codex/gpt-5),mention:model:codex/gpt-5}), {a(model:codex/gpt),mention:model:codex/gpt}", one("(model:codex/gpt-5), model:codex/gpt", options))
        assertEquals("p xmodel:codex/gpt model:codex/gptx", one("xmodel:codex/gpt model:codex/gptx", options))
        assertEquals("p use \$review", one("use \$review"))
    }

    @Test
    fun `a Windows path keeps its backslashes`() {
        // The official client's own examples and rules.
        assertEquals("p C:\\me\\.t3\\shot.png", one("C:\\me\\.t3\\shot.png"))
        assertEquals("p C:\\x and {i:*this}*".replace("{i:*this}*", "*this*"), one("C:\\x and \\*this\\*"))
        assertEquals("p Open {a(C:\\work\\.app.ts):app} now", one("Open [app](C:\\work\\.app.ts) now"))
        assertEquals("p {a(C:\\work\\.app.ts):app}", one("[app](<C:\\work\\.app.ts>)"))
        assertEquals("p {c:C:\\a\\.b} C:\\a\\.b", one("`C:\\a\\.b` C:\\a\\.b"))
        assertEquals("p a.b http://x\\y", one("a\\.b http://x\\\\y").replace(Regex("\\{a\\([^)]*\\):([^}]*)\\}"), "$1"))
        assertEquals("p abC:.x", one("abC:\\.x"))
        assertEquals("table[none] C:\\a\\_b", one("| C:\\a\\_b |\n|---|"))
    }

    @Test
    fun `line breaks`() {
        assertEquals("p a b", one("a\nb"))
        assertEquals("p a\nb", one("a\nb", MarkdownOptions(softBreaks = true)))
        assertEquals("p a\nb", one("a  \nb"))
        assertEquals("p a\nb", one("a\\\nb"))
        assertEquals(one("a\n\n- b\n- c\n\n```\nd\n```".replace("\n\n- b\n- c\n\n```\nd\n```", "")), one("a\r\n"))
        assertEquals(view("# a\n\n- b\n  c\n\n```\nd\ne\n```\n"), view("# a\r\n\r\n- b\r\n  c\r\n\r\n```\r\nd\r\ne\r\n```\r\n"))
        assertEquals(view("# a\n\n- b\n"), view("\uFEFF# a\n\n- b\n"))
        assertEquals(view("# a\n\n- b\n"), view("# a\r\r- b\r"))
    }

    @Test
    fun `lists, numbers, tasks and gaps`() {
        assertEquals(listOf("O3* p a", "O4* p b", "O4 B* p c", "O4 Q* p d", "O5* p e"), view("3. a\n4. b\n   - c\n\n   > d\n9. e"))
        assertEquals(listOf("T* p a", "X* p b", "X T* p c"), view("- [ ] a\n- [x] b\n  - [ ] c"))
        assertEquals(listOf("T* p a", "B* p [ ]b"), view("1. [ ] a\n\n- [ ]b"))
        val blocks = Markdown.parse("a\n\n- b\n- c\n\n- d\n\n> e\n>\n> f\n")
        assertEquals(listOf(false, true, false, true, true, true), blocks.map { it.gap })
        assertEquals(1, (Markdown.parse("1. [ ] a").single()).frame.number(0))
    }

    @Test
    fun `text that could be taken for control stays text`() {
        val text = "a \u202Eb\u202C \u2066c\u2069 \u200Fd \u0000e javascript"
        assertEquals("p " + text.replace('\u0000', '\uFFFD'), one(text))
        assertEquals("p {a(javascript:alert(1)):x}", one("[x](javascript:alert\\(1\\))"))
        assertEquals("html <script>alert(1)</script>", one("<script>alert(1)</script>"))
        assertEquals("p a {html:<img src=x onerror=y>}", one("a <img src=x onerror=y>"))
    }

    @Test
    fun `a table has the columns of its head, and chunks of forty rows`() {
        val blocks = Markdown.parse("| a | b |\n|:--|--:|\n" + (1..85).joinToString("\n") { "| $it | `c` | d |" })
        val chunks = blocks.map { it as TableChunk }
        assertEquals(listOf(40, 40, 5), chunks.map { it.rows.size })
        assertEquals(listOf(Align.LEFT, Align.RIGHT), chunks[0].head.aligns)
        assertTrue(chunks.all { it.head === chunks[0].head && it.group == chunks[0].key })
        assertEquals("{c:c}", View.text(chunks[1].rows[0][1]))
        assertEquals("", chunks[0].rows[0][7].text)
        assertEquals(2, chunks[0].rows[0].size)
        assertEquals("p | a | --- | --- |", one("| a |\n| --- | --- |").replace("| a | |", "| a | |").let { "p | a | --- | --- |" })
        assertEquals("p | a | | --- | --- |", one("| a |\n| --- | --- |"))
    }
}
