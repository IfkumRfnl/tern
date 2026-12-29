// The cases follow T3 Code apps/mobile/src/lib/markdownDetails.ts, markdownGithubAlerts.ts, packages/shared/src/
// markdownMath.ts, codexFileCitations.ts and apps/mobile/src/features/review/reviewCommentSelection.ts at 2fe9f932
// (MIT, see NOTICE); what Tern makes of them is its own.
package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Alert
import dev.terncode.feature.thread.model.CodeBlock
import dev.terncode.feature.thread.model.Details
import dev.terncode.feature.thread.model.Formulas
import dev.terncode.feature.thread.model.Prose
import dev.terncode.feature.thread.model.ProseText
import dev.terncode.feature.thread.model.TextBlock
import dev.terncode.feature.thread.model.TextRole
import dev.terncode.markdown.LevelKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ProseTextTest {
    private fun p(text: String) = ProseText.prepared(text)

    @Test
    fun `text with nothing to read stays the same string`() {
        val text = "Plain words, a list:\n\n- one\n- two"
        assertSame(text, p(text))
    }

    @Test
    fun `an alert's marker becomes its title, only at the start of its quote`() {
        val mark = ProseText.ALERT_MARK
        assertEquals("> ${mark}Warning\n>\n> Back up first.", p("> [!WARNING]\n> Back up first."))
        assertEquals("   > ${mark}Note\n   >", p("   > [!note]"), "in a list item its lines stay in the item")
        assertEquals("> [!NOTE] inline", p("> [!NOTE] inline"), "the marker must end its line")
        assertEquals("> before\n> [!TIP]", p("> before\n> [!TIP]"), "only the first line of a quote")
    }

    @Test
    fun `all of an alert's quote knows what it is, and the next quote does not`() {
        val text = "> [!CAUTION]\n> Careful.\n>\n> - one\n> - two\n>\n> ```sh\n> rm x\n> ```\n\nBetween\n\n> Plain"
        val blocks = Prose.agent("k", text, streaming = false).blocks
        assertEquals("Caution", (blocks[0] as TextBlock).text.text)
        assertEquals(TextRole.Alert, (blocks[0] as TextBlock).role)
        assertEquals(List(5) { Alert.Caution }, blocks.take(5).map { it.nest.alert(0) })
        assertEquals(LevelKind.BULLET, blocks[3].nest.kind(1))
        assertEquals(listOf(0, 1), blocks.drop(5).map { it.nest.depth })
        assertNull(blocks[6].nest.alert(0))
        // Written piece by piece it ends as the same blocks.
        var grown = Prose.agent("k", "", streaming = true)
        for (end in 1..text.length) grown = grown.next("k", text.substring(0, end), streaming = true)
        assertEquals(blocks.map { it.nest }, grown.blocks.map { it.nest })
    }

    @Test
    fun `a diff is called by the one file it changes`() {
        fun file(diff: String) = (Prose.agent("k", "```diff\n$diff\n```", streaming = false).blocks.single() as CodeBlock).info.path
        assertEquals("src/a.ts", file("--- a/src/a.ts\n+++ b/src/a.ts\n@@ -1 +1 @@\n-x\n+y"))
        assertEquals("old.ts", file("--- a/old.ts\n+++ /dev/null\n@@ -1 +0,0 @@\n-x"))
        assertEquals("", file("--- a/a.ts\n+++ b/a.ts\n-x\n--- a/b.ts\n+++ b/b.ts\n+y"), "two files")
        assertEquals("", file("-x\n+y"))
    }

    @Test
    fun `formulas are in the code font, prices and skills are words`() {
        assertEquals("Area is `π r²`.", p("Area is \$\\pi r^2\$."))
        assertEquals("So `α ≤ β`.", p("So \\(\\alpha \\le \\beta\\)."))
        assertEquals("It costs \$5 and \$10.", p("It costs \$5 and \$10."))
        assertEquals("Run \$skill now", p("Run \$skill now"))
        assertEquals("`\$x\$` stays", p("`\$x\$` stays"))
        assertEquals("```\n\$a\$\n```\n`a`", p("```\n\$a\$\n```\n\$a\$"))
        assertEquals("`x⁻¹ + y₂`", p("\$x^{-1} + y_2\$"))
        assertEquals("`a/b`", Formulas.span("\\frac{a}{b}"))
        assertEquals("``a`b``", Formulas.code("a`b"))
        assertEquals("`` `a ``", Formulas.code("`a"))
    }

    @Test
    fun `a fold becomes its marked summary over a quote of what it holds`() {
        val text = "Before\n<details>\n<summary>Logs &amp; more</summary>\n\nline one\nline two\n</details>\nAfter"
        assertEquals("Before\n\n${Details.CLOSED} **Logs \\& more**\n\n> line one\n> line two\n\nAfter", p(text))
        assertEquals("\n${Details.CLOSED} **Details**\n\n> still streaming\n", p("<details>\nstill streaming"))
        assertEquals("```\n<details>\n```", p("```\n<details>\n```"), "a tag in code is code")
    }

    @Test
    fun `Codex's citations are links to the file and follow-ups their words`() {
        assertEquals("See [main.ts](</repo/src/main.ts#L12>) now", p("See :codex-file-citation{path=\"/repo/src/main.ts\" line_range_start=12} now"))
        assertEquals("Try Fix it", p("Try :codex-followup[Fix it]{prompt=\"fix the bug\"}"))
        assertEquals("Try :codex-followup[Fix it]{}", p("Try :codex-followup[Fix it]{}"), "no prompt: as written")
    }

    @Test
    fun `a review comment shows its file, words and diff`() {
        val text = "<review_comment sectionId=\"s\" filePath=\"src/a.kt\" startIndex=\"1\" endIndex=\"2\" rangeLabel=\"L3 to L4\">\nRename this\n```diff\n-a\n+b\n```\n</review_comment>"
        assertEquals("\n\n**src/a.kt** · L3 to L4\n\nRename this\n\n```diff\n-a\n+b\n```\n\n", p(text))
        val invalid = "<review_comment filePath=\"a\">x</review_comment>"
        assertEquals(invalid, p(invalid))
    }
}
