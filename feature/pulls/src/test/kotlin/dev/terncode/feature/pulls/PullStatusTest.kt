// Cases from T3 Code apps/mobile/src/features/pull-requests/pullRequestStatus.test.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import dev.terncode.feature.prose.ProseText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PullStatusTest {
    private fun review(state: String, at: String, author: String = "julius") =
        Comment("$state:$at", "review", author, false, ProseText.of(""), "", at, "", state, emptyList(), false)

    private fun activity(comments: List<Comment>, commits: List<Commit> = emptyList()) = Activity(comments, emptyList(), commits, emptyList(), false)

    private fun check(status: String) = Check(status, "", CheckTone.Skipped, null, false, status)

    @Test
    fun `uses each reviewer's latest verdict even when history arrives out of order`() {
        val r = PullStatus.reviews(emptyList(), activity(listOf(review("CHANGES_REQUESTED", "2026-10-10T10:00:00Z"), review("APPROVED", "2026-10-10T09:00:00Z"))))
        assertEquals("Changes requested", r.summary.title)
        assertEquals(1, r.reviews.size)
    }

    @Test
    fun `does not claim a dismissed approval or an approval preceding the latest commit`() {
        val approved = review("APPROVED", "2026-10-10T09:00:00Z")
        assertEquals(emptyList<ReviewWord>(), PullStatus.reviews(emptyList(), activity(listOf(approved, review("DISMISSED", "2026-10-10T10:00:00Z")))).reviews)
        val r = PullStatus.reviews(listOf("julius"), activity(listOf(approved), listOf(Commit("abc123", "Update", "", "2026-10-10T10:00:00Z"))))
        assertEquals("Awaiting review", r.summary.title)
        assertEquals(listOf(true), r.reviews.map { it.outdated })
    }

    @Test
    fun `keeps an approval when a later review only comments, and normalizes provider spelling`() {
        val r = PullStatus.reviews(emptyList(), activity(listOf(review("approved", "2026-10-10T09:00:00Z"), review("COMMENTED", "2026-10-10T10:00:00Z"))))
        assertEquals("Approved by julius", r.summary.title)
        assertEquals(1, r.reviews.size)
        assertEquals("Changes requested", PullStatus.reviews(emptyList(), activity(listOf(review("changes-requested", "2026-10-10T11:00:00Z")))).summary.title)
    }

    @Test
    fun `prioritizes failed checks while others are running`() {
        val s = PullStatus.checks(listOf(check("success"), check("pending"), check("failure")))
        assertEquals("1 check failing", s.title)
        assertEquals("1 of 3", s.count)
        val c = PullStatus.checks(listOf(check("success"), check("cancelled")))
        assertEquals("1 check failing", c.title)
        assertEquals(StatusTone.Bad, c.tone)
    }

    @Test
    fun `all passed, none reported`() {
        assertEquals("All checks passed", PullStatus.checks(listOf(check("success"), check("success"))).title)
        assertEquals("No checks reported", PullStatus.checks(emptyList()).title)
        assertEquals("Checks running", PullStatus.checks(listOf(check("success"), check("pending"))).title)
    }
}
