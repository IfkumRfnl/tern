package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.bar.pieces
import dev.terncode.feature.inbox.fake.FakeInboxSource
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.search.CommandResult
import dev.terncode.feature.inbox.search.InboxSearch
import dev.terncode.feature.inbox.search.ProjectResult
import dev.terncode.feature.inbox.search.SearchCommand
import dev.terncode.feature.inbox.search.SearchFilter
import dev.terncode.feature.inbox.search.SearchRange
import dev.terncode.feature.inbox.search.SnippetMarks
import dev.terncode.feature.inbox.search.ThreadResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InboxSearchTest {
    private val now = System.currentTimeMillis()
    private val source = FakeInboxSource(CoroutineScope(Dispatchers.Unconfined), rows = 200, live = false)
    private val search = InboxSearch()

    private fun find(q: String, filter: SearchFilter? = null) = search.results(source.state.value, q, filter, now)

    private fun titles(q: String, filter: SearchFilter? = null) = find(q, filter).map {
        when (it) {
            is ThreadResult -> it.row.title
            is CommandResult -> it.command.title
            is ProjectResult -> it.project.name
            else -> it.key
        }
    }

    @Test
    fun `without a query the first rows of the inbox, best next to the thumb`() {
        assertEquals(
            listOf("Fix flaky upload test", "Add retry to the sync job", "Rename the billing webhooks", "Tidy the build scripts"),
            titles("").take(4),
        )
        assertEquals(9, find("").size)
    }

    @Test
    fun `the prototype's search for settings`() {
        val found = find("set")
        assertEquals(SearchCommand.Settings, (found[0] as CommandResult).command)
        val thread = found.filterIsInstance<ThreadResult>().first { it.row.title == "Move strings out of the settings screen" }
        assertEquals(listOf(SearchRange(24, 27)), thread.ranges)
    }

    @Test
    fun `commands by keyword, projects by name`() {
        assertEquals("Usage", titles("limits").first { it == "Usage" })
        assertTrue(find("tide").any { it is ProjectResult && it.project.name == "tidepool" })
    }

    @Test
    fun `a filter leaves only threads of that machine or project`() {
        val only = find("e", SearchFilter(environmentId = "cloud"))
        assertTrue(only.all { it is ThreadResult && it.row.key.environmentId == "cloud" })
        val lumen = find("", SearchFilter(projectId = "lumen"))
        assertTrue(lumen.isNotEmpty() && lumen.all { (it as ThreadResult).row.project.id == "lumen" })
    }

    @Test
    fun `hits in messages follow and never repeat a local result`() {
        val before = titles("glossary")
        source.dispatch(InboxAction.SearchMessages("glossary"))
        val after = find("glossary")
        assertEquals(before, titles("glossary").take(before.size))
        assertTrue(after.drop(before.size).all { (it as ThreadResult).fromMessages })
        assertEquals(after.size, after.map { it.key }.toSet().size)
    }

    @Test
    fun `keys are unique and the limits hold`() {
        val found = find("the")
        assertEquals(found.size, found.map { it.key }.toSet().size)
        assertTrue(find("fix").count { it is ThreadResult } <= 20)
    }

    @Test
    fun `text in pieces`() {
        assertEquals(listOf("ab" to false, "cd" to true, "e" to false), pieces("abcde", listOf(SearchRange(2, 4))))
        assertEquals(listOf("abc" to true), pieces("abc", listOf(SearchRange(0, 3))))
        assertEquals(listOf("abc" to false), pieces("abc", emptyList()))
        assertEquals(listOf("abc" to false), pieces("abc", listOf(SearchRange(2, 9))))
        assertEquals(listOf("" to false), pieces("", emptyList()))
        fun marked(text: String, query: String) = pieces(text, SnippetMarks.of(text, query)).filter { it.second }.map { it.first }
        assertEquals(listOf("Café", "re\u0301sume\u0301"), marked("Café or re\u0301sume\u0301", "resume cafe"))
        assertEquals(listOf("open café"), marked("open the café, then open café", "\"open cafe\""))
    }

    @Test
    fun `a thousand threads are ranked in a few milliseconds here`() {
        val big = FakeInboxSource(CoroutineScope(Dispatchers.Unconfined), rows = 1000, live = false).state.value
        val engine = InboxSearch()
        for (q in listOf("s", "se", "set", "sett", "fix the parser", "zzzz")) repeat(30) { engine.results(big, q, null, now) }
        val times = listOf("s", "se", "set", "sett", "fix the parser", "zzzz").map { q ->
            val t0 = System.nanoTime()
            engine.results(big, q, null, now)
            q to (System.nanoTime() - t0) / 1000
        }
        println("search of 1000 rows, microseconds: $times")
        assertTrue(times.all { it.second < 60_000 }, times.toString())
    }
}
