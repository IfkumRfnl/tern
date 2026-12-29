// Ported from T3 Code packages/client-runtime/src/state/threadHistoryMerge.test.ts and threads-sync.test.ts at 2fe9f932, with the
// cases of #48720 (5d9b0c0f) that the test cull of #49319 left out (MIT, see NOTICE).
package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.HistoryPage
import dev.terncode.sync.Synthetic.SYNCHRONIZED
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.send
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.thread.HistoryBudget
import dev.terncode.sync.thread.HistoryResult
import dev.terncode.sync.thread.ThreadSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** One "Load earlier" tap goes on to the user's message before, within its bounds; a jump goes on to its entry. */
class HistoryPagingTest {
    private val clock = FakeClock()
    private val transport = FakeTransport()
    private val sink get() = transport.threadSinks.last()

    /** Answers a cursor with what [pages] says for it; an unknown cursor fails. */
    private class Pages(val answer: (String) -> String?) : FakeHttp() {
        val asked = ArrayList<String>()
        val through = ArrayList<String?>()

        override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) {
            asked += request.cursor
            through += request.throughEntryId
            done(answer(request.cursor)?.let { HistoryLoad.Page(DirectDecoder.historyPage(it)) } ?: HistoryLoad.Failed("no page"))
        }
    }

    /** Times the session told of a change. */
    private var told = 0

    private fun session(http: FakeHttp, cursor: String, tail: Int): ThreadSession {
        val s = ThreadSession(THREAD, SyncPorts(transport, http, FakeStore(), clock)) { _, _ -> told++ }.also { it.open() }
        s.connected(true)
        val history = ""","historyCursor":"$cursor","hasMoreHistory":true,"latestLocalTurnOrdinal":$tail"""
        sink.send(snapshot(items = 1, history = history) { command(tail) }.replace("\"sourceItemId\":\"item-1\"", "\"sourceItemId\":\"item-$tail\""), SYNCHRONIZED)
        return s
    }

    private fun command(n: Int) = item(n, type = "command_execution", extra = ""","input":"ls"""")

    private fun message(n: Int, intent: String, by: String) = item(n, type = "user_message", extra = ""","inputIntent":"$intent","createdBy":"$by"""")

    private fun notification(n: Int) = item(n, type = "notification", extra = ""","summary":"Checks finished","outcome":"completed"""")

    private fun page(items: List<String>, next: String?, earlier: Boolean = false): String {
        val rows = items.mapIndexed { i, it -> """{"position":$i,"visibility":"local","sourceThreadId":"$THREAD","sourceItemId":"${Regex("\"id\":\"([^\"]+)\"").find(it)!!.groupValues[1]}","item":$it}""" }
        return """{"snapshotSequence":1,"items":[${rows.joinToString(",")}],"nextCursor":${next?.let { "\"$it\"" }},"hasMoreHistory":${next != null}""" +
            (if (earlier) ""","hasEarlierUserMessage":true""" else "") + "}"
    }

    private fun load(s: ThreadSession, through: String? = null): HistoryResult? {
        var result: HistoryResult? = null
        s.loadEarlier(through) { result = it }
        return result
    }

    @Test
    fun `keeps paging across notifications and agent turns when hasEarlierUserMessage is set, within per-click bounds`() {
        val one = page(listOf(notification(1)), "c0", earlier = true)
        val notification = DirectDecoder.historyPage(one)
        val next = HistoryBudget.EMPTY.next(notification)
        assertEquals(HistoryBudget(1, 1, one.length.toLong()), next)
        assertNotNull(HistoryBudget(HistoryBudget.MAX_PAGES - 2, 1, 1).next(notification))
        assertNull(HistoryBudget(HistoryBudget.MAX_PAGES - 1, 1, 1).next(notification))
        assertNotNull(HistoryBudget(1, HistoryBudget.MAX_ITEMS - 2, 1).next(notification))
        assertNull(HistoryBudget(1, HistoryBudget.MAX_ITEMS - 1, 1).next(notification))
        assertNull(HistoryBudget(1, 1, HistoryBudget.MAX_BYTES - 1).next(notification))
        assertNull(HistoryBudget.EMPTY.next(DirectDecoder.historyPage(page(listOf(notification(1)), "c0"))))
        val work = DirectDecoder.historyPage(page(listOf(command(1)), "c0"))
        assertNotNull(HistoryBudget.EMPTY.next(work))
        assertNull(HistoryBudget.EMPTY.next(HistoryPage(work.items, "c0", hasMoreHistory = true, emptyList(), detached = true, hasEarlierUserMessage = true)))
        assertNull(HistoryBudget.EMPTY.next(HistoryPage(work.items, "c0", hasMoreHistory = false, emptyList(), hasEarlierUserMessage = true)))
    }

    /** Pages 3, 2 and 1: [first] alone, a command, and the turn that opened it all. */
    private fun stopsAt(first: String, humanBefore: Boolean): List<String> {
        val pages = mapOf("3" to listOf(first), "2" to listOf(command(2)), "1" to listOf(message(1, "turn_start", if (humanBefore) "user" else "agent")))
        val http = Pages { cursor -> pages[cursor]?.let { page(it, (cursor.toInt() - 1).toString(), earlier = humanBefore && cursor != "1") } }
        assertEquals(HistoryResult.Loaded, load(session(http, "3", 4)))
        return http.asked
    }

    @Test
    fun `stops paging earlier history at an agent-started turn, a notification, a lone human steer, or the human turn before a steer`() {
        assertEquals(listOf("3"), stopsAt(message(3, "turn_start", "agent"), humanBefore = false))
        assertEquals(listOf("3"), stopsAt(notification(3), humanBefore = false))
        assertEquals(listOf("3"), stopsAt(message(3, "steer", "user"), humanBefore = false))
        assertEquals(listOf("3", "2", "1"), stopsAt(message(3, "steer", "user"), humanBefore = true))
    }

    @Test
    fun `caps automatic history continuation per Load earlier click and resumes on the next click`() {
        val total = HistoryBudget.MAX_PAGES + 2
        val http = Pages { cursor ->
            val n = cursor.toInt()
            if (n == 1) page(listOf(message(1, "turn_start", "user")), null) else page(listOf(command(n)), (n - 1).toString(), earlier = true)
        }
        val s = session(http, total.toString(), total + 1)
        assertEquals(HistoryResult.Loaded, load(s))
        val first = (0 until HistoryBudget.MAX_PAGES).map { (total - it).toString() }
        assertEquals(first, http.asked)
        assertFalse(s.state.history.loading)
        assertTrue(s.state.history.hasMoreHistory)
        assertEquals("2", s.state.history.historyCursor)
        assertEquals(HistoryResult.Loaded, load(s))
        assertEquals(first + listOf("2", "1"), http.asked)
        assertFalse(s.state.history.hasMoreHistory)
        assertTrue(s.state.data!!.rows.any { it.sourceItemId == "item-1" })
    }

    @Test
    fun `loads a long unwrapped turn through its user message and resumes failed pages`() {
        val older = listOf(message(0, "turn_start", "user")) + (1 until 1_000).map(::command)
        var failed = false
        val http = Pages { cursor ->
            when {
                cursor == "before-user" -> page(emptyList(), cursor)
                cursor == "925" && !failed -> null.also { failed = true }
                else -> {
                    val end = cursor.toInt()
                    val start = maxOf(0, end - 75)
                    page(older.subList(start, end), if (start == 0) "before-user" else start.toString())
                }
            }
        }
        val s = session(http, "1000", 1_000)
        assertTrue(load(s) is HistoryResult.Failed)
        assertEquals(listOf("1000", "925"), http.asked)
        assertEquals(HistoryResult.Loaded, load(s))
        assertEquals((0..1_000).map { "item-$it" }, s.state.data!!.rows.map { it.sourceItemId })
        assertEquals("before-user", s.state.history.historyCursor)
        assertTrue(s.state.history.hasMoreHistory)
        assertFalse(s.state.history.loading)
        assertEquals(listOf("925", "925"), http.asked.subList(1, 3))
        assertEquals("History did not advance.", (load(s) as HistoryResult.Failed).message)
        assertFalse(s.state.history.loading)
    }

    @Test
    fun `a jump pages on to its message and shows the pages in one step`() {
        val pages = mapOf("30" to (21..29), "20" to (11..20), "10" to (1..10))
        val http = Pages { cursor ->
            pages[cursor]?.let { range -> page(range.map { if (it == 5) message(5, "turn_start", "user") else command(it) }, if (cursor == "10") null else (cursor.toInt() - 10).toString()) }
        }
        val s = session(http, "30", 30)
        val before = told
        assertEquals(HistoryResult.Loaded, load(s, through = "message-5"))
        assertEquals(listOf("30", "20", "10"), http.asked)
        assertEquals(listOf("message-5", "message-5", "message-5"), http.through)
        assertTrue(s.state.data!!.rows.any { it.sourceItemId == "item-5" })
        assertFalse(s.state.history.hasMoreHistory)
        // Loading, then the three pages at once.
        assertEquals(2, told - before)
    }
}
