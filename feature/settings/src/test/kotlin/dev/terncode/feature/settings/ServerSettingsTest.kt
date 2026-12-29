package dev.terncode.feature.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ServerSettingsTest {
    private val config = Json.parseToJsonElement(
        """{"settings":{"defaultRuntimeMode":"full-access","agentFeedback":{"mode":"off"},"projectSettingsOverrides":{"p":{"defaultRuntimeMode":"auto","unknownKey":1}}}}""",
    )

    @Test
    fun `a project's own word counts before the machine's`() {
        assertEquals("full-access", (settingOf(config, "defaultRuntimeMode", null) as JsonPrimitive).content)
        assertEquals("auto", (settingOf(config, "defaultRuntimeMode", "p") as JsonPrimitive).content)
        assertEquals("full-access", (settingOf(config, "defaultRuntimeMode", "other") as JsonPrimitive).content)
        assertEquals("off", (settingOf(config, "agentFeedback.mode", null) as JsonPrimitive).content)
    }

    @Test
    fun `a project's words are sent whole, with those this app does not know`() {
        assertEquals("""{"defaultRuntimeMode":"auto"}""", patchOf(config, "defaultRuntimeMode", JsonPrimitive("auto"), null).toString())
        assertEquals("""{"agentFeedback":{"mode":"auto"}}""", patchOf(config, "agentFeedback.mode", JsonPrimitive("auto"), null).toString())
        assertEquals("""{"projectSettingsOverrides":{"p":{"defaultRuntimeMode":"auto","unknownKey":1,"defaultAutoPull":true}}}""", patchOf(config, "defaultAutoPull", JsonPrimitive(true), "p").toString())
        assertEquals("""{"projectSettingsOverrides":{"p":{"unknownKey":1}}}""", clearOf(config, setOf("defaultRuntimeMode"), "p").toString())
    }
}
