// Labels and references follow T3 Code packages/shared/src/composerContextReferences.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.ContextReferences
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ContextReferencesTest {
    private fun record(kind: String, id: String, label: String): JsonObject = buildJsonObject {
        put("version", 1)
        put("kind", kind)
        put("contextId", id)
        put("label", label)
    }

    @Test
    fun `a reference names the record with a clean label`() {
        assertEquals("[Reply: a b](t3-context://v1/response/c-1)", ContextReferences.reference("response", "c-1", "Reply: [a]\nb"))
        assertEquals("![shot](t3-context://v1/image/i1)", ContextReferences.reference("image", "i1", "shot"))
        assertEquals("thread", ContextReferences.label("  [] ", "thread"))
        assertEquals(200, ContextReferences.label("x".repeat(300), "file").length)
    }

    @Test
    fun `the text names what it references, not a look-alike`() {
        val text = "see [#4](t3-context://v1/review-comment/abc) and [x](t3-context://v1/Bad/abc) or [y](https://x/t3-context://v1/a/b)"
        assertEquals(setOf("abc"), ContextReferences.named(text))
    }

    @Test
    fun `chips that the words do not name are named before them, and a pick taken out of the words is dropped`() {
        val reply = record("response", "r1", "Reply: hello")
        val pull = record("review-comment", "p1", "#4")
        val gone = record("environment", "environment_vps", "VPS")
        val bound = ContextReferences.bind("Look at [#4](t3-context://v1/review-comment/p1)", listOf(reply to false, pull to true, gone to true))
        assertEquals(listOf("r1", "p1"), bound.records.map { it["contextId"]!!.jsonPrimitive.content })
        assertEquals("[Reply: hello](t3-context://v1/response/r1)\n\n", bound.before)
        assertEquals("[Reply: hello](t3-context://v1/response/r1)", ContextReferences.bind(" ", listOf(reply to false)).before)
    }

    @Test
    fun `a machine is T3's environment record`() {
        val r = ContextReferences.environment("env-vps", "Hetzner [VPS]")
        assertEquals("environment_env-vps", r["contextId"]!!.jsonPrimitive.content)
        assertEquals("Hetzner VPS", r["label"]!!.jsonPrimitive.content)
        assertEquals("env-vps", r["environmentId"]!!.jsonPrimitive.content)
    }
}
