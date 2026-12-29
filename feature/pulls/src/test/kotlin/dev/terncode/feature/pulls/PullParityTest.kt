package dev.terncode.feature.pulls

import java.io.File
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PullParityTest {
    private val key = PullKey("e", "p", "github.com", "acme/rocket", 3)
    private fun pull(json: String) = Pull(key, Json.parseToJsonElement(json))

    @Test
    fun `a saved reaction outlives a poll from before it and ends with the report that has it`() {
        val pending = PendingReactions()
        val before = listOf(Reaction("heart", 2, false))
        val heart = pending.begin("", "heart", true, before)
        val eyes = pending.begin("", "eyes", true, before)
        assertEquals(listOf(Reaction("heart", 3, true), Reaction("eyes", 1, true)), pending.over("", before))
        pending.end("", "heart", heart, saved = true)
        pending.end("", "eyes", eyes, saved = false)
        val stale = listOf(Reaction("heart", 2, false))
        pending.reported("", stale)
        assertEquals(listOf(Reaction("heart", 3, true)), pending.over("", stale), "the refused one is gone, the saved one stays")
        val fresh = listOf(Reaction("heart", 5, true))
        pending.reported("", fresh)
        assertSame(fresh, pending.over("", fresh))
    }

    @Test
    fun `an action is offered only where the pull request as it stands takes it`() {
        val can = """"capabilities":{"actions":["merge","update-branch","delete-branch","disable-auto-merge"],"mergeMethods":["squash"],"updateMethods":["merge"]},"mergeCapabilities":{"squash":true}"""
        val behind = pull("""{"state":"open","baseComparison":"behind","behindBy":2,"mergeability":"conflicting",$can}""")
        assertFalse(behind.can("merge"))
        assertFalse(behind.can("update-branch"), "a conflicting branch cannot be updated")
        assertTrue(pull("""{"state":"open","baseComparison":"behind","mergeability":"mergeable",$can}""").can("update-branch"))
        assertFalse(pull("""{"state":"merged",$can}""").can("delete-branch"), "the host does not say it can")
        val queued = pull("""{"state":"open","autoMergeEnabled":true,"mergeQueue":{"state":"awaiting-checks","position":2},$can}""")
        assertTrue(queued.can("disable-auto-merge"))
        assertEquals("Queued (#2, awaiting checks)", queued.mergeStatus())
    }

    @Test
    fun `a row takes a newer verdict of the same branches and no older one`() {
        fun row(at: String, head: String = "fix") = rowOf("e", Json.parseToJsonElement("""{"projectId":"p","host":"github.com","repository":"acme/rocket","number":3,"state":"open","headBranch":"$head","baseBranch":"main","updatedAt":"$at","mergeability":"unknown"}"""))
        val detail = pull("""{"state":"open","headBranch":"fix","baseBranch":"main","updatedAt":"2026-12-20T10:00:00Z","mergeability":"conflicting"}""")
        assertTrue(row("2026-12-20T10:00:00Z").withVerdict(detail).conflicts)
        assertFalse(row("2026-12-20T11:00:00Z").withVerdict(detail).conflicts)
        assertFalse(row("2026-12-20T09:00:00Z", "other").withVerdict(detail).conflicts)
    }

    @Test
    fun `relative addresses are of the page and an artifact's links never leave its host`() {
        val github = PageLinks("github", "https://github.com/acme/rocket/pull/3")
        assertEquals("https://github.com/acme/rocket/blob/main/a.png", github.resolve("../blob/main/a.png"))
        assertEquals("https://cdn.example/a.png", github.resolve("//cdn.example/a.png"))
        assertEquals("https://x.example/a", github.resolve("https://x.example/a"))
        assertEquals("https://gitlab.com/acme/rocket/uploads/ab/a.png", PageLinks("gitlab", "https://gitlab.com/acme/rocket/-/merge_requests/3").resolve("/uploads/ab/a.png"))
        assertEquals("https://github.com/acme/rocket/pull/3/artifacts/x", PageLinks.ofArtifact("x", "https://github.com/acme/rocket/pull/3/artifacts/7"))
        assertNull(PageLinks.ofArtifact("//evil.example/x", "https://github.com/acme/rocket/pull/3/artifacts/7"))
    }

    @Test
    fun `an artifact cannot close the frame it is shown in`() {
        val doc = artifactDocument("""<b>&quot;</b>"><script>top.x()</script>""", preview = true)
        assertTrue("srcdoc=\"&lt;b>&amp;quot;&lt;/b>&quot;>&lt;script>top.x()&lt;/script>\"" in doc)
        assertTrue("sandbox=\"allow-scripts\"" in doc && "default-src 'none'" in doc)
    }

    @Test
    fun `phrases, handles, drive paths and two authors are read as T3 reads them`() {
        assertEquals("rate limit", PullQuery.parse("\"rate limit\"").text)
        assertEquals("octo", PullQuery.parse("author:@octo").author)
        assertEquals("@me", PullQuery.parse("author:@me").author)
        assertEquals("C:\\work\\a.kt", PullQuery.parse("C:\\work\\a.kt").text)
        val f = PullFilter(author = "menu").payload("author:a author:b", null)
        assertFalse("filters" in f, "the menu's author does not come back")
    }

    @Test
    fun `a drafts file that is not understood is never written over`(@TempDir dir: File) {
        val file = File(dir, "drafts.json").apply { writeText("""{"version":2,"entries":[1]}""") }
        val drafts = PullDrafts(file)
        assertTrue(drafts.read(key).isEmpty)
        assertFalse(drafts.write(key, ReviewDraft("mine")))
        assertEquals("""{"version":2,"entries":[1]}""", file.readText())
    }
}
