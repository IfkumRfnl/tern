package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.contentOf
import dev.terncode.feature.thread.model.outputPictures
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.PictureMarks
import dev.terncode.feature.thread.view.PictureSource
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.protocol.model.TurnItem
import java.util.Base64
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Pictures in messages and tool answers: what is loaded, and what the machine is asked for. */
class PictureMarksTest {
    @Test
    fun `a web picture is fetched by its address, and a data picture is bounded`() {
        assertEquals(PictureSource.Web("https://example.com/a.png"), PictureMarks.sourceOf(PictureMarks.ofMarkdown("https://example.com/a.png", "t", "/repo")!!))
        assertEquals(PictureSource.Web("https://example.com/a"), PictureMarks.sourceOf(PictureMarks.ofMarkdown("//example.com/a", "t", "/repo")!!))
        // SVG is drawn now (AndroidSVG), on the web and in a data address, whose percent text is UTF-8.
        assertEquals(PictureSource.Web("https://example.com/a.svg"), PictureMarks.sourceOf(PictureMarks.ofMarkdown("https://example.com/a.svg", "t", "/repo")!!))
        val svg = PictureMarks.ofMarkdown("data:image/svg+xml;utf8,%3Csvg%3E%C3%A9%3C/svg%3E", "t", "/repo")!!
        assertEquals("<svg>é</svg>", String((PictureMarks.sourceOf(svg) as PictureSource.Inline).bytes, Charsets.UTF_8))
        val bytes = byteArrayOf(1, 2, 3)
        val inline = PictureMarks.ofMarkdown("data:image/png;base64," + Base64.getEncoder().encodeToString(bytes), "t", "/repo")!!
        assertArrayEquals(bytes, (PictureMarks.sourceOf(inline) as PictureSource.Inline).bytes)
        assertNull(PictureMarks.inline("data:image/png;base64," + "A".repeat(PictureMarks.MOST_INLINE)), "too long")
        val broken = PictureMarks.inline("data:image/png;base64,***")!!
        assertNull(PictureMarks.sourceOf(broken), "not base64, and no throw")
    }

    @Test
    fun `a workspace picture asks for its thread and path, and a mark keeps them exactly`() {
        val mark = PictureMarks.ofMarkdown("shots/a b.png", "thread-1", "/repo ")!!
        assertEquals(PictureSource.Media("thread-1", "/repo /shots/a b.png", hostOnly = true), PictureMarks.sourceOf(mark))
        assertEquals(PictureSource.Output("t", "item-1", 2), PictureMarks.sourceOf(PictureMarks.output("t", "item-1", 2)))
        assertNull(PictureMarks.sourceOf(AttachmentMark("att-1", "a.png", true)), "an attachment stays an upload")
    }

    @Test
    fun `a tool's pictures are asked for by place, up to eight, with no empty words`() {
        val many = tool("[" + List(10) { """{"type":"image","mimeType":"image/png"}""" }.joinToString(",") + "]")
        assertEquals(8, outputPictures(many).size)
        assertEquals(PictureSource.Output("thread", "tool-1", 7), PictureMarks.sourceOf(outputPictures(many).last()))
        val alone = contentOf(tool("""[{"type":"image","mimeType":"image/png"},{"type":"image","mimeType":"image/webp"}]"""), false, "Tool") as StepContent.Output
        assertEquals("", alone.text)
        assertEquals(2, alone.pictures.size)
        assertEquals(0, outputPictures(tool("""[{"type":"image","mimeType":"image/png"}]""", viewed = "/repo/a.png")).size, "a picture it opened comes by path")
    }

    private fun tool(output: String, viewed: String? = null): TurnItem =
        Make.item("dynamic_tool", "tool-1", "toolName" to "shot", "output" to Json.parseToJsonElement(output), *listOfNotNull(viewed?.let { "viewedImagePath" to it }).toTypedArray())
}
