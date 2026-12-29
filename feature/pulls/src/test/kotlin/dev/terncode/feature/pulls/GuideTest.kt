package dev.terncode.feature.pulls

import dev.terncode.diff.PatchReader
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GuideTest {
    private val json = """{"guide":{"headSha":"a","generatedAt":"2026-01-01T00:00:00Z","stops":[{"title":"One","summary":"s","attention":{"kind":"risk","note":"n"},"excerpts":[{"path":"a.kt","side":"new","start":2,"end":3,"caption":""}],"files":[{"path":"a.kt"},{"path":"b.kt","note":"x"}],"notes":[{"path":"a.kt","line":2,"title":"t","body":"b"}],"questions":["q"]}]},"run":RUN,"currentHeadSha":"b"}"""

    @Test
    fun `what the machine says`() {
        val s = GuideState.of(Json.parseToJsonElement(json.replace("RUN", """{"_tag":"Failed","headSha":"a","detail":"no"}""")))
        assertTrue(s.stale)
        // It failed for another state of the change.
        assertEquals("", s.failure)
        assertFalse(s.running)
        val stop = s.guide!!.stops.single()
        assertEquals(listOf("a.kt", "b.kt"), stop.paths)
        assertEquals("A risk to judge" to "n", stop.attention)
        assertEquals("A", stop.notes.single().mark)
        assertTrue(GuideState.of(Json.parseToJsonElement(json.replace("RUN", """{"_tag":"Running","headSha":"b"}"""))).running)
        assertNull(GuideState.of(Json.parseToJsonElement("""{"guide":null,"run":null,"currentHeadSha":null}""")).guide)
    }

    @Test
    fun `an excerpt takes along what it replaced`() {
        val f = PatchReader.read("diff --git a/a.kt b/a.kt\n--- a/a.kt\n+++ b/a.kt\n@@ -1,3 +1,4 @@\n one\n-two\n+2\n+two and a half\n three\n").files.single()
        assertEquals(1..3, linesOf(f, Excerpt("a.kt", false, 2, 3, "")))
        assertEquals(1..3, linesOf(f, Excerpt("a.kt", true, 2, 2, "")))
        assertNull(linesOf(f, Excerpt("a.kt", false, 40, 50, "")))
    }
}
