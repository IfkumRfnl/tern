package dev.terncode.feature.pulls

import dev.terncode.diff.LineKind
import dev.terncode.diff.PatchReader
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PullsTest {
    private val key = PullKey("e", "p", "github.com", "o/r", 7)

    private fun pull(more: String) = Pull(key, Json.parseToJsonElement("""{"title":"T","body":"b <!-- hidden -->","state":"open","isDraft":false,$more}"""))

    @Test
    fun `what the host can do and the viewer may`() {
        val p = pull(
            """"capabilities":{"diff":true,"comment":true,"actions":["merge","close"],"mergeMethods":["merge","squash"],"review":{"inlineComment":true,"reply":true,"resolve":true,"verdicts":["comment","approve"]}},
            "viewerPermissions":{"actions":["merge"],"comment":true,"resolve":false,"verdicts":["comment"],"requestReviewers":true},"mergeCapabilities":{"merge":false,"squash":true,"rebase":true}""",
        )
        assertTrue(p.allows("merge"))
        assertFalse(p.allows("close"))
        assertEquals(listOf("squash"), p.mergeMethods)
        assertEquals(listOf("comment"), p.canReview)
        assertFalse(p.canResolve)
        assertEquals(PullState.Open, p.state)
    }

    @Test
    fun `a filter says only what it narrows`() {
        assertEquals("""{"state":"open","limit":50}""", PullFilter().payload("", null).toString())
        assertEquals("""{"state":"all","involvement":"reviewing","projectId":"p","limit":50,"query":"x","filters":{"draft":"hide","labels":[["bug"]]}}""", PullFilter("all", "reviewing", draft = "hide", labels = listOf("bug"), project = "e" to "p").payload(" x ", null).toString())
    }

    @Test
    fun `where a comment stands`() {
        val patch = PatchReader.read("diff --git a/x.kt b/x.kt\n--- a/x.kt\n+++ b/x.kt\n@@ -1,3 +1,3 @@\n one\n-two\n+zwei\n three\n")
        val f = patch.files.single()
        val added = (0 until f.size).first { f.kind(it) == LineKind.Added }
        val removed = (0 until f.size).first { f.kind(it) == LineKind.Removed }
        assertEquals("""{"path":"x.kt","position":{"kind":"added","newLine":2},"body":"b"}""", PullDrafts.comment(f, LineDraft(0, added, null, "b")).toString())
        assertEquals("""{"path":"x.kt","position":{"kind":"context","oldLine":3,"newLine":3,"side":"right"},"startPosition":{"kind":"deleted","oldLine":2},"body":"b"}""", PullDrafts.comment(f, LineDraft(0, f.size - 1, removed, "b")).toString())
    }

    @Test
    fun `checks that failed come first`() {
        val all = checksOf(Json.parseToJsonElement("""[{"name":"a","status":"success"},{"name":"b","status":"failure","url":"javascript:x"},{"name":"c","status":"pending"}]""").let { (it as kotlinx.serialization.json.JsonArray).toList() })
        assertEquals(listOf("b", "c", "a"), all.map { it.name })
        assertEquals(null, all[0].url)
        assertEquals(key, PullKey.of(key.args().toList() + "changes"))
    }
}
