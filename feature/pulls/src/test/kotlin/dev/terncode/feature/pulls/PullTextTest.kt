// The first cases follow T3 Code packages/client-runtime/src/pullRequestMarkdown.test.ts ("pull request body
// segmentation", "media tables") at 2fe9f932 (MIT, see NOTICE): where T3 lifts a video or a table out as its own
// segment, here it becomes the markdown that shows it. The rest are ours, for GitHub's templates.
package dev.terncode.feature.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PullTextTest {
    private fun md(body: String) = PullText.markdown(body).trim()

    @Test
    fun `reads the source out of a video tag, including a multi-line one`() {
        assertEquals("![Video](https://example.com/a.webm)", md("<video controls>\n  <source src=\"https://example.com/a.webm\">\n</video>"))
        for (body in listOf(
            "<video src=\"https://example.org/right.mp4\" data-src=\"https://example.org/wrong.mp4\"></video>",
            "<video data-src=\"https://example.org/wrong.mp4\" src=\"https://example.org/right.mp4\"></video>",
        )) assertEquals("![Video](https://example.org/right.mp4)", md(body))
        assertEquals("![Video](https://example.org/demo.mp4?token=abc)", md("<video src=https://example.org/demo.mp4?token=abc></video>"))
        assertEquals("![Video](https://example.org/a.mp4?x=1&y=2)", md("<video src=\"https://example.org/a.mp4?x=1&amp;y=2\"></video>"))
        assertEquals("![Video](https://example.org/a.mp4?x=1&y=2&z=3)", md("<video><source src=\"https://example.org/a.mp4?x=1&#38;y=2&#x26;z=3\"></video>"))
        assertEquals("![Video](https://example.org/a.mp4?x=1&amp;y=2)", md("<video src=\"https://example.org/a.mp4?x=1&amp;amp;y=2\"></video>"))
    }

    @Test
    fun `refuses a non-http source rather than making a link out of it`() {
        val body = "<video src=\"javascript:alert(1)\"></video>"
        assertEquals(body, md(body))
        assertFalse("javascript" in md("<img src=\"javascript:alert(1)\" alt=\"x\">"))
    }

    @Test
    fun `the img tag GitHub writes for a dropped image is a picture`() {
        val body = "<img width=\"1414\" alt=\"image\" src=\"https://github.com/user-attachments/assets/7195f963-51a9-4331-be74-3e06be760422\" />"
        assertEquals("![image](https://github.com/user-attachments/assets/7195f963-51a9-4331-be74-3e06be760422)", md(body))
    }

    @Test
    fun `leaves an ordinary link alone, whether it is bare or written as markdown`() {
        val body = "https://example.com/page\n\n[the docs](https://example.com/docs)"
        assertEquals(body, md(body))
    }

    @Test
    fun `never changes what is inside fenced or indented code, or a code span`() {
        for (body in listOf("```\n<video src=\"https://example.com/demo.mp4\"></video>\n```", "~~~html\n<details><summary>x</summary></details>\n~~~", "Text\n\n    <br>\n    <b>x</b>", "Use `<br>` and `<b>`")) {
            assertEquals(body, md(body))
        }
        assertEquals("```\n<b>\n```\n**after**", md("```\n<b>\n```\n<b>after</b>"))
    }

    @Test
    fun `keeps GitHub's before and after table together, a cell for each`() {
        val before = "https://github.com/user-attachments/assets/c69c7c1c-ef2f-47dd-97e8-fe42e40712eb"
        val after = "https://github.com/user-attachments/assets/1867b6ec-4f88-4248-b2df-6b0f9808105b"
        val out = md("Intro\n\n<table>\n<tr><th>Before</th><th>After</th></tr>\n<tr>\n<td>\n\n$before\n\n</td>\n<td>\n\n$after\n\n</td>\n</tr>\n</table>\n\nOutro")
        assertEquals("Intro\n\n\n| Before | After |\n| --- | --- |\n| $before | $after |\n\n\nOutro", out)
    }

    @Test
    fun `a table with a cell over two columns stays as it was written`() {
        val body = "<table><tr><td colspan=\"2\">x</td></tr></table>"
        assertTrue(md(body).contains("colspan"))
    }

    @Test
    fun `GitHub's folds, headings and inline tags read as markdown`() {
        val out = md("<details>\n<summary>Screenshots</summary>\n\n<p align=\"center\"><b>Bold</b> and <i>it</i>, <code>x()</code><br>next</p>\n</details>")
        assertTrue("**Screenshots**" in out, out)
        assertTrue("**Bold** and *it*, `x()`\nnext" in out, out)
        assertFalse('<' in out, out)
        assertEquals("## Summary", md("<h2>Summary</h2>"))
        assertEquals("[the docs](https://example.com/d)", md("<a href=\"https://example.com/d\">the docs</a>"))
        assertEquals("[![logo](https://e.com/l.png)](https://e.com)", md("<a href=\"https://e.com\"><img src=\"https://e.com/l.png\" alt=\"logo\"></a>"))
    }

    @Test
    fun `text without a tag is returned as it is`() {
        val body = "a < b and c > d\r\n- item"
        assertEquals(body, PullText.markdown(body))
    }
}
