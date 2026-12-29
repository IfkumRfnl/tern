// The shape of T3 Code's review drafts at 2fe9f932 (MIT, see NOTICE): packages/client-runtime/src/pullRequestReviewDrafts.ts
// (pullRequestReviewKey, ReviewDraftDocument) and apps/mobile/src/features/pull-requests/usePullRequestReviewDraft.ts.
package dev.terncode.feature.pulls

import dev.terncode.calls.text
import dev.terncode.diff.LineKind
import dev.terncode.diff.PatchReader
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PullDraftsTest {
    private val key = PullKey("env-1", "project-1", "github.com", "acme/web", 7)
    private val patch = PatchReader.read("diff --git a/x.kt b/x.kt\n--- a/x.kt\n+++ b/x.kt\n@@ -1,3 +1,3 @@\n one\n-two\n+zwei\n three\n")

    private fun folder(): File = Files.createTempDirectory("drafts").toFile()

    @Test
    fun `the key is T3's pullRequestReviewKey`() {
        assertEquals("""["env-1","project-1","github.com","acme/web",7]""", PullDrafts.keyOf(key))
    }

    @Test
    fun `a draft is read again from the file, and an empty one leaves it`() {
        val file = File(folder(), "pull-request-drafts/drafts.json")
        val f = patch.files.single()
        val added = (0 until f.size).first { f.kind(it) == LineKind.Added }
        val comment = PullDrafts.kept(f, LineDraft(0, added, null, "Why zwei?"), "abc123")
        assertTrue(PullDrafts(file).write(key, ReviewDraft("Looks good", "", listOf(comment))))
        val document = Json.parseToJsonElement(file.readText()).jsonObject
        assertEquals("1", document["version"].toString())
        val again = PullDrafts(file).read(key)
        assertEquals("Looks good", again.summary)
        assertEquals("abc123", again.comments.single().text("headSha"))
        assertEquals("+zwei".removePrefix("+"), again.comments.single().text("code"))
        assertTrue(PullDrafts(file).write(key, ReviewDraft()))
        assertFalse(PullDrafts.keyOf(key) in Json.parseToJsonElement(file.readText()).jsonObject["drafts"]!!.jsonObject)
    }

    @Test
    fun `a kept comment finds its line again, and none where the lines differ`() {
        val f = patch.files.single()
        val removed = (0 until f.size).first { f.kind(it) == LineKind.Removed }
        val d = LineDraft(0, f.size - 1, removed, "Both lines")
        val placed = PullDrafts.place(PullDrafts.kept(f, d, "abc123"), patch)
        assertEquals(LineDraft(0, f.size - 1, removed, "Both lines", "x.kt"), placed)
        val other = PatchReader.read("diff --git a/x.kt b/x.kt\n--- a/x.kt\n+++ b/x.kt\n@@ -10,1 +10,1 @@\n-ten\n+zehn\n")
        assertNull(PullDrafts.place(PullDrafts.kept(f, d, "abc123"), other))
    }

    @Test
    fun `a file that cannot be read is said, and not written over`() {
        val file = File(folder(), "drafts.json").apply { writeText("{not json") }
        val store = PullDrafts(file)
        assertEquals(ReviewDraft().isEmpty, store.read(key).isEmpty)
        assertEquals("Could not restore review drafts. Reopen this screen to retry.", store.trouble)
        assertFalse(store.write(key, ReviewDraft("x")))
        assertEquals("{not json", file.readText())
    }
}
