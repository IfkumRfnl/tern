package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.EntryMaker
import dev.terncode.feature.thread.model.StepLine
import dev.terncode.feature.thread.model.ToolIcon
import dev.terncode.feature.thread.model.stepOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** Which picture stands for a tool: only one that the machine gives. */
class ToolIconTest {
    private val png = "data:image/png;base64,AAAA"
    private val dark = "data:image/png;base64,BBBB"

    private fun step(id: String, vararg more: Pair<String, Any?>) = stepOf(Make.item("dynamic_tool", id, "toolName" to "something", *more))!!
    private fun source(key: String, icon: Any? = null) = "toolSource" to mapOf("key" to key, "name" to "Linear", "kind" to "integration") + if (icon == null) emptyMap() else mapOf("icon" to icon)

    @Test
    fun `an address on the web is not called on, the server's own icon stands in`() {
        val website = "toolIcon" to mapOf("_tag" to "website", "pageUrl" to "https://example.invalid/", "faviconUrl" to "https://example.invalid/favicon.ico")
        assertNull(step("1", website).icon)
        assertEquals(ToolIcon.Server("linear"), step("2", website, source("mcp:Linear")).icon)
        assertEquals(ToolIcon.Inline(png, dark), step("3", "toolIcon" to mapOf("_tag" to "themed-logo", "logoUrl" to png, "logoUrlDark" to dark), source("mcp:Linear")).icon)
        assertEquals(ToolIcon.App("com.example.app", ""), step("4", "toolIcon" to mapOf("_tag" to "native-app", "app" to mapOf("_tag" to "app-id", "appId" to "com.example.app"))).icon)
    }

    @Test
    fun `a group has the icon of its first source, else of the last call with one, and none while it runs`() {
        val app = "toolIcon" to mapOf("_tag" to "native-app", "app" to mapOf("_tag" to "display-name", "displayName" to "Notes"))
        val plain = step("1")
        val sourced = step("2", source("mcp:Linear"))
        val notes = step("3", app)
        assertEquals(ToolIcon.Server("linear"), EntryMaker.summary(listOf(plain, sourced, notes), null).icon)
        assertEquals(ToolIcon.App("", "Notes"), EntryMaker.summary(listOf(notes, plain), null).icon)
        assertNull(EntryMaker.summary(listOf(plain, sourced), StepLine("Working")).icon)
        assertNull(EntryMaker.summary(listOf(plain), null).icon)
    }
}
