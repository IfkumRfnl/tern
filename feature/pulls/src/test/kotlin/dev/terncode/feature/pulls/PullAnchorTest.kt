package dev.terncode.feature.pulls

import dev.terncode.feature.prose.ProseText
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PullAnchorTest {
    private val pr = "https://github.com/acme/rocket/pull/7"

    @Test
    fun `a link opens the comment or the file it names`() {
        assertArrayEquals(arrayOf("at", "issuecomment-12"), PullAnchors.route("$pr#issuecomment-12"))
        assertArrayEquals(arrayOf("at", "discussion_r5"), PullAnchors.route("$pr/files#r5"))
        // sha256("src/a.kt")
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest("src/a.kt".toByteArray()).joinToString("") { "%02x".format(it) }
        assertArrayEquals(arrayOf("changes", digest), PullAnchors.route("$pr/files#diff-${digest}R10"))
        assertTrue(PullAnchors.pathMatches(digest, "src/a.kt"))
        assertArrayEquals(arrayOf("changes"), PullAnchors.route("$pr/files"))
        assertArrayEquals(emptyArray<String>(), PullAnchors.route(pr))
    }

    @Test
    fun `the conversation that holds the linked comment is the one brought up`() {
        fun comment(id: String, url: String) = Comment(id, "", "ana", false, ProseText.of("x"), "x", "2026-01-01", "", "", emptyList(), false, url = url)
        val talk = Talk("t1", "a.kt", 3, false, false, false, listOf(comment("c2", "$pr#discussion_r5")), 0, null, true)
        val activity = Activity(listOf(comment("c1", "$pr#issuecomment-12")), listOf(talk), emptyList(), emptyList(), false)
        assertEquals("t1".let { "t$it" }, anchoredKey("discussion_r5", activity))
        assertEquals("cc1", anchoredKey("issuecomment-12", activity))
    }
}
