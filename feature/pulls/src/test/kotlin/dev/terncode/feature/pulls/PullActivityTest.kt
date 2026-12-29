// The rules of T3 Code's packages/client-runtime/src/pullRequestActivityFilter.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import dev.terncode.feature.prose.ProseText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PullActivityTest {
    private fun comment(id: String, bot: Boolean = false, verdict: String = "") = Comment(id, "comment", if (bot) "ci-bot" else "sam", bot, ProseText.of("x"), "x", "2026-12-01T10:00:00Z", "", verdict, emptyList(), false)

    private fun talk(id: String, resolved: Boolean = false, vararg comments: Comment) = Talk(id, "a.kt", 3, false, resolved, false, comments.toList(), 0, null, true)

    private val activity = Activity(
        comments = listOf(comment("c1"), comment("c2", bot = true), comment("c3", bot = true, verdict = "APPROVED"), comment("c4", verdict = "dismissed"), comment("t1c")),
        talks = listOf(talk("t1", false, comment("t1c")), talk("t2", true, comment("t2c")), talk("t3", false, comment("t3c", bot = true))),
        commits = listOf(Commit("abc", "Fix", "sam", "2026-12-01T09:00:00Z")),
        reactions = emptyList(),
        isCut = false,
    )

    @Test
    fun `by default bots and resolved or dismissed are left out, a bot's verdict is not`() {
        val (shown, hidden) = ActivityFilter.apply(activity, ActivityFilter())
        assertEquals(listOf("c1", "c3"), shown.comments.map { it.id })
        assertEquals(listOf("t1"), shown.talks.map { it.id })
        assertEquals(1, shown.commits.size)
        assertEquals(4, hidden)
    }

    @Test
    fun `everything shows when asked for`() {
        val (shown, hidden) = ActivityFilter.apply(activity, ActivityFilter(bots = true, resolved = true))
        assertEquals(listOf("c1", "c2", "c3", "c4"), shown.comments.map { it.id })
        assertEquals(3, shown.talks.size)
        assertEquals(0, hidden)
    }

    @Test
    fun `comments or commits alone`() {
        assertEquals(0, ActivityFilter.apply(activity, ActivityFilter(kind = "comments")).first.commits.size)
        val commits = ActivityFilter.apply(activity, ActivityFilter(kind = "commits", bots = true, resolved = true)).first
        assertEquals(0, commits.comments.size + commits.talks.size)
        assertEquals(1, commits.commits.size)
    }
}
