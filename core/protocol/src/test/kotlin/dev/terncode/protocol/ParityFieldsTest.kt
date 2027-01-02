package dev.terncode.protocol

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.json.ProtocolJson
import dev.terncode.protocol.model.Captain
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.ShellThreadUpdated
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserInputRequestItem
import dev.terncode.protocol.model.ViewedImages
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Fields T3 added after the pin (tasks/PARITY-2026-12-05.md, A "Protocol"), read alike by both decoders. */
class ParityFieldsTest {
    private fun question(more: String) =
        """{"type":"user_input_request","id":"i","threadId":"t","requestId":"r","questions":[{"id":"q","header":"h","question":"Which?","options":[{"label":"A","description":""}],"multiSelect":true$more}]}"""

    private fun both(text: String): List<UserInputRequestItem> =
        listOf(DirectDecoder.turnItem(text), ProtocolJson.turnItems.decodeFromString(TurnItem.serializer(), text)).map { it as UserInputRequestItem }

    /** contracts orchestrationV2.ts at 3c7d5356 (#48334): `minSelections`, a positive int, optional. */
    @Test
    fun `a multi-select question says how many it needs`() {
        assertEquals(listOf(2, 2), both(question(""","minSelections":2""")).map { it.questions.single().minSelections })
        both(question("")).forEach { assertNull(it.questions.single().minSelections) }
        assertNull(DirectDecoder.turnItem(question(""","minSelections":0""")).let { it as UserInputRequestItem }.questions.single().minSelections, "not a positive int")
    }

    private fun shellThread(more: String) =
        """{"kind":"thread.updated","sequence":3,"location":"active","thread":{"id":"t","projectId":"p","title":"T","tags":[]$more,"createdAt":"2026-12-01T00:00:00.000Z"}}"""

    private fun groupOf(text: String): List<ShellThread.ThreadGroup?> =
        listOf(DirectDecoder.shellItem(text), ProtocolJson.shellItem(text)).map { (it as ShellThreadUpdated).thread.group }

    /** contracts orchestrationV2.ts at f4d575a3e: the Thread groups beta's `group`, optional and nullable; older servers leave it out. */
    @Test
    fun `a shell row reads its thread group, and none where there is none`() {
        val group = ShellThread.ThreadGroup("review-1", "Review reported bugs")
        assertEquals(listOf(group, group), groupOf(shellThread(""","group":{"id":"review-1","name":"Review reported bugs"}""")))
        assertEquals(listOf(null, null), groupOf(shellThread("")))
        assertEquals(listOf(null, null), groupOf(shellThread(""","group":null""")))
        val row = DirectDecoder.shellItem(shellThread(""","group":{"id":"g","name":"G"}""")) as ShellThreadUpdated
        assertEquals("2026-12-01T00:00:00.000Z", row.thread.createdAt, "what follows it is read too")
        assertNull((DirectDecoder.shellItem(shellThread(""","group":{"id":"g"}""")) as ShellThreadUpdated).thread.group, "a group without a name is none")
    }

    /** contracts orchestrationV2.ts at d623a105f: `ThreadCaptain`, with the captain's own words once it has said some. */
    @Test
    fun `a shell row says that it is a captain, and where its work stands`() {
        fun captains(more: String) = listOf(DirectDecoder.shellItem(shellThread(more)), ProtocolJson.shellItem(shellThread(more))).map { (it as ShellThreadUpdated).thread.captain }
        val captain = Captain("2027-01-02T08:00:00.000Z", "Login fix in review")
        assertEquals(listOf(captain, captain), captains(""","captain":{"promotedAt":"2027-01-02T08:00:00.000Z","status":"Login fix in review"}"""))
        assertEquals(listOf(null, null), captains(""","captain":null"""))
    }

    private fun tool(status: String, path: String) =
        """{"type":"dynamic_tool","id":"i","threadId":"t","status":"$status","toolName":"Read","viewedImagePath":"$path","input":{"file_path":"$path"}}"""

    /**
     * T3 #48920: a tool that opened a picture names it and no longer carries its bytes. The path rules are mediaPreview.ts
     * at a6a6e3ce, and the case of a running and a failed Read is presentation.test.ts ("workEntriesViewedImages") at 2fe9f932.
     */
    @Test
    fun `a tool that opened a picture names its path, once it has run`() {
        val decoded = listOf(DirectDecoder.turnItem(tool("completed", "/repo/a.png")), ProtocolJson.turnItems.decodeFromString(TurnItem.serializer(), tool("completed", "/repo/a.png")))
        assertEquals(listOf("/repo/a.png", "/repo/a.png"), decoded.map { ViewedImages.of(it as DynamicToolItem) })
        assertNull(ViewedImages.of(DirectDecoder.turnItem(tool("running", "/repo/b.png")) as DynamicToolItem), "its file may not be there yet")
        assertNull(ViewedImages.of(DirectDecoder.turnItem(tool("failed", "/repo/c.png")) as DynamicToolItem))
        assertEquals("/repo/Shot.PNG", ViewedImages.previewPath("  /repo/Shot.PNG "))
        assertEquals("file:///repo/a.webp", ViewedImages.previewPath("file:///repo/a.webp"))
        assertEquals("C:\\repo\\a.jpg", ViewedImages.previewPath("C:\\repo\\a.jpg"))
        for (no in listOf(null, "", "/repo/a.txt", "https://x.test/a.png", "/repo/a\nb.png", "/" + "a".repeat(4096) + ".png")) {
            assertNull(ViewedImages.previewPath(no), no)
        }
    }
}
