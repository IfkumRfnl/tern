package dev.terncode.design

import dev.terncode.design.project.ProjectMark
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProjectMarkTest {
    /** What T3's own `projectMonogram` and `projectMonogramColor` give, run in Node at a721f863 (build/lead/mono). */
    private val official = listOf(
        Triple("tern-code", "TC", 3), Triple("harbour", "HR", 5), Triple("reef", "RF", 4), Triple("T3 Code", "T3", 16),
        Triple("my app 2", "M2", 11), Triple("web3", "W3", 9), Triple("Café Noir", "CN", 7), Triple("日本語プロジェクト", "日", 7),
        Triple("a", "AA", 7), Triple("", "PR", 15), Triple("x9y", "X9", 10),
        Triple("hello world again", "HA", 4), Triple("Straße", "SE", 4),
    )

    @Test
    fun `a project has the mark and colour it has in T3`() {
        for ((name, text, color) in official) {
            assertEquals(text, ProjectMark.monogram(name), name)
            assertEquals(color, ProjectMark.colorOf(name), name)
        }
    }

    @Test
    fun `a chosen icon wins over the monogram`() {
        assertEquals("🐢", ProjectMark.of("e", "reef", "/r", null, mapOf("kind" to "emoji", "emoji" to "🐢")).emoji)
        ProjectMark.of("e", "reef", "/r", null, mapOf("kind" to "monogram", "text" to "Ζ", "color" to "teal")).let {
            assertEquals("Ζ", it.text)
            assertEquals(8, it.color)
            assertEquals(true, it.chosen)
        }
        assertEquals(11, ProjectMark.of("e", "reef", "/r", null, mapOf("kind" to "lucide", "name" to "box", "color" to "blue")).color)
        assertEquals(false, ProjectMark.of("e", "reef", "/r", "public/favicon.ico", null).chosen)
    }
}
