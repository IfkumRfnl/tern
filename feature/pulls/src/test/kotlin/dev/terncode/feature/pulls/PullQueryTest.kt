package dev.terncode.feature.pulls

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PullQueryTest {
    @Test
    fun `typed qualifiers become filters and the rest is searched`() {
        val q = PullQuery.parse("""crash label:bug,"needs review" -label:wip author:@me is:draft review:approved status:pending repo:a/b team:x area:core fix""")
        assertEquals("crash fix", q.text)
        assertEquals(listOf(listOf("bug", "needs review"), listOf("area:core")), q.labels)
        assertEquals(listOf("wip"), q.excludedLabels)
        assertEquals("@me", q.author)
        assertEquals("only", q.draft)
        assertEquals("approved", q.review)
        assertEquals(null, q.checks)
        assertEquals(
            """{"state":"open","limit":50,"query":"x","filters":{"draft":"only","labels":[["bug"],["ui"]]}}""",
            PullFilter(labels = listOf("bug")).payload("x label:ui is:draft", null).toString(),
        )
    }
}
