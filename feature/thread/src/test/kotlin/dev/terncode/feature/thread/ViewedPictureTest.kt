// What the step of a Read shows follows T3 Code packages/client-runtime/src/work-log/itemDetail.ts (`formatToolValue` with an
// image preview) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.ToolDetail
import dev.terncode.feature.thread.model.contentOf
import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.feature.thread.view.StepContent
import dev.terncode.feature.thread.view.ViewedPicture
import dev.terncode.protocol.decode.direct.DirectDecoder
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ViewedPictureTest {
    @Test
    fun `a picture a tool opened is named by its thread and path, apart from attachments`() {
        val mark = ViewedPicture.mark("thread-1", "/repo/shots/a b.png ")
        assertEquals("a b.png ", mark.name)
        assertEquals(true, mark.image)
        assertEquals("thread-1" to "/repo/shots/a b.png ", ViewedPicture.of(mark), "the path as it was, its end too")
        assertEquals("C:\\repo\\x.jpg", ViewedPicture.of(ViewedPicture.mark("t", "C:\\repo\\x.jpg"))?.second)
        assertEquals("x.jpg", ViewedPicture.mark("t", "C:\\repo\\x.jpg").name)
        assertNull(ViewedPicture.of(AttachmentMark("att-1", "a.png", true)))
    }

    @Test
    fun `the step shows the words beside the picture, never the picture's own block`() {
        fun beside(json: String) = ToolDetail.valueText(ToolDetail.parse(json) ?: JsonPrimitive(json), imagePreview = true)
        val png = """{"type":"image","source":{"type":"base64","media_type":"image/png","data":"AA=="}}"""
        assertNull(beside("""{"type":"image","source":{"type":"path"}}"""))
        assertEquals("Read 1 image", beside("""{"structuredContent":{"type":"image"},"content":[$png,{"type":"text","text":"Read 1 image"}]}"""))
        assertNull(beside("""{"structuredContent":{"type":"image"},"content":[$png]}"""))
        assertEquals("{\n  \"ok\": true\n}", beside("""{"ok":true}"""))
        assertEquals("plain", beside("plain"))
        val read = """{"type":"dynamic_tool","id":"i","threadId":"t","status":"completed","toolName":"Read","viewedImagePath":"/repo/a.png","input":{"file_path":"/repo/a.png"},"output":{"type":"image"}}"""
        assertEquals(StepContent.Output("file_path /repo/a.png"), contentOf(DirectDecoder.turnItem(read)!!, false, "Read"))
        val text = read.replace(""""viewedImagePath":"/repo/a.png",""", "")
        assertEquals(StepContent.Output("[image]"), contentOf(DirectDecoder.turnItem(text)!!, false, "Read"), "no picture: the read's one line")
    }
}
