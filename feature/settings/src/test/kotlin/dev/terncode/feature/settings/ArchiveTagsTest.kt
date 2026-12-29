package dev.terncode.feature.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ArchiveTagsTest {
    private val threads = (Json.parseToJsonElement(
        """[{"id":"a","tags":["secret"]},{"id":"b","tags":["work"]},{"id":"c","lineage":{"parentThreadId":"a","sideChat":true}},{"id":"d"}]""",
    ) as JsonArray).toList()

    @Test
    fun `the archive hides what the tag filter hides, side chats with their parent, and nothing while it is off`() {
        val tags = JsonArray(listOf(JsonPrimitive(" secret ")))
        assertEquals(setOf("a", "c"), ArchiveTags.hidden(threads, JsonPrimitive(true), tags))
        assertEquals(emptySet<String>(), ArchiveTags.hidden(threads, JsonPrimitive(false), tags))
    }
}
