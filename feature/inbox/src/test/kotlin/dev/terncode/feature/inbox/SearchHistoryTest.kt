// The rules of T3 Code packages/client-runtime/src/searchQueryHistory.ts at 2fe9f932 (MIT, see NOTICE); T3 has no test
// of its own for it.
package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.search.SearchHistory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SearchHistoryTest {
    @Test
    fun `the newest query goes first, trimmed, once`() {
        assertEquals(listOf("auth"), SearchHistory.remember(emptyList(), "  auth "))
        assertEquals(listOf("auth", "deploy"), SearchHistory.remember(listOf("deploy", "auth"), "auth"))
        assertEquals(listOf("deploy"), SearchHistory.remember(listOf("deploy"), "   "), "a blank query is not kept")
    }

    @Test
    fun `ten are kept`() {
        val many = (1..10).map { "q$it" }
        val next = SearchHistory.remember(many, "new")
        assertEquals(10, next.size)
        assertEquals("new", next.first())
        assertEquals("q9", next.last())
    }

    @Test
    fun `what was saved is read back clean`() {
        assertEquals(listOf("a", "b"), SearchHistory.read(listOf(" a", null, "", "b", "a ")))
        assertEquals(10, SearchHistory.read((1..12).map { "q$it" }).size)
    }
}
