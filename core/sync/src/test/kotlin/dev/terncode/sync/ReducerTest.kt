package dev.terncode.sync

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.sync.Synthetic.THREAD
import dev.terncode.sync.Synthetic.event
import dev.terncode.sync.Synthetic.item
import dev.terncode.sync.Synthetic.run
import dev.terncode.sync.Synthetic.snapshot
import dev.terncode.sync.thread.HistoryMerge
import dev.terncode.sync.thread.LocaleOrder
import dev.terncode.sync.thread.PartialWindow
import dev.terncode.sync.thread.PullRequestLinks
import dev.terncode.sync.thread.ThreadInput
import dev.terncode.sync.thread.ThreadReducer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Rules of `orchestrationV2Projection.ts` and `threadHistoryMerge.ts` that seeded faults showed no golden to reach. */
class ReducerTest {
    /** Items 1 to 3 with the ordinals 11 to 13. */
    private fun late(n: Int, run: String = "run-1", ordinal: Int = n + 10) =
        item(n).replace("\"ordinal\":$n,", "\"ordinal\":$ordinal,").replace("\"runId\":\"run-1\"", "\"runId\":\"$run\"")

    private fun reducer(text: String) = ThreadReducer().also { it.install((ThreadInput.decode(text) as ThreadInput.Snapshot).data) }

    private fun windowed(runs: String = run()) = reducer(snapshot(runs = runs) { late(it) })

    private fun ThreadReducer.send(type: String, payload: String, window: PartialWindow? = null): Boolean =
        apply((ThreadInput.decode(event(500, type, payload)) as ThreadInput.Event).event, window)

    private fun ThreadReducer.ids() = data!!.rows.map { it.sourceItemId.removePrefix("item-") }

    private fun page(vararg items: Pair<Int, String>) = DirectDecoder.historyPage(
        """{"snapshotSequence":1,"items":[${items.joinToString(",") { (n, text) -> """{"position":0,"visibility":"local","sourceThreadId":"$THREAD","sourceItemId":"item-$n","item":$text}""" }}],"nextCursor":null,"hasMoreHistory":false}""",
    )

    @Test
    fun `an unknown item at the watermark is older history, one above it is new`() {
        val window = PartialWindow(13)
        assertFalse(windowed().send("turn-item.updated", late(50, "run-9", ordinal = 13), window))
        assertTrue(windowed().send("turn-item.updated", late(50, "run-9", ordinal = 14), window))
    }

    @Test
    fun `items of a run that has not finished are new, whatever their ordinal`() {
        val window = PartialWindow(13)
        val queued = windowed(run() + "," + run("run-2", "queued"))
        assertTrue(queued.send("turn-item.updated", late(50, "run-2", ordinal = 5), window))
        assertEquals("50", queued.ids().first())
        assertFalse(windowed(run() + "," + run("run-2", "completed")).send("turn-item.updated", late(50, "run-2", ordinal = 5), window))
    }

    @Test
    fun `rows a snapshot should not have shown go with the first run event, whichever run it is about`() {
        val r = reducer(snapshot(runs = run(status = "rolled_back")))
        assertEquals(3, r.ids().size)
        r.send("run.created", run("run-2"))
        assertTrue(r.ids().isEmpty())
    }

    @Test
    fun `a row with the highest ordinal there is still goes by its id`() {
        val r = reducer(snapshot())
        r.send("turn-item.updated", item(3).replace("item-3", "item-00"))
        assertEquals(listOf("1", "2", "00", "3"), r.ids())
        r.send("turn-item.updated", item(3).replace("item-3", "item-4"))
        assertEquals(listOf("1", "2", "00", "3", "4"), r.ids())
    }

    @Test
    fun `new rows of a page that reaches into what is held go where their ordinals say`() {
        val data = reducer(snapshot()).data!!
        val merged = HistoryMerge.merge(data, page(20 to item(20), 2 to item(2)), null)
        assertEquals(listOf("item-1", "item-2", "item-3", "item-20"), merged.rows.map { it.sourceItemId })
        assertTrue(merged.rows[1] === data.rows[1])
    }

    @Test
    fun `a page shows a request card that was kept outside the window, as it is now, and no other hidden item`() {
        val card = item(9, type = "approval_request", status = "waiting", extra = ""","requestId":"r","requestKind":"command"""")
        val held = item(8)
        val data = reducer(snapshot().replace("\"turnItems\":[", "\"turnItems\":[$card,$held,")).data!!
        val merged = HistoryMerge.merge(data, page(9 to card.replace("waiting", "completed"), 8 to held), null)
        assertEquals(listOf("item-1", "item-2", "item-3", "item-9"), merged.rows.map { it.sourceItemId })
        assertEquals("waiting", merged.rows[3].item.status.wire)
    }

    @Test
    fun `a page does not bring rolled back rows back`() {
        val data = reducer(snapshot(runs = run() + "," + run("run-2", "rolled_back"))).data!!
        val merged = HistoryMerge.merge(data, page(20 to late(20, "run-2"), 21 to item(21)), null)
        assertEquals(listOf("item-1", "item-2", "item-3", "item-21"), merged.rows.map { it.sourceItemId })
    }

    /** Printed by Node's `localeCompare` (tools/toolchain, ICU root), see the report of T-0102. */
    @Test
    fun `ids sort as in JavaScript`() {
        val order = "_-,;:!?.'\"()[]{}@*/\\&#%`^+<=>|~$0123456789aAbBcCdDeEfFgGhHiIjJkKlLmMnNoOpPqQrRsStTuUvVwWxXyYzZ"
        assertEquals(order, ('!'..'~').map { it.toString() }.sortedWith(LocaleOrder).joinToString(""))
        val pairs = listOf("a-b" to "ab", "aB" to "Ab", "a" to "B", "item-10" to "item-2", "Ab" to "aa", "ab" to "Ab", "A1" to "a:", "a" to "A", "Aa" to "aA", "aab" to "AAa")
        assertEquals(listOf(-1, -1, -1, -1, 1, -1, 1, -1, 1, 1), pairs.map { (a, b) -> Integer.signum(LocaleOrder.compare(a, b)) })
    }

    @Test
    fun `a pull request link replaces the one with its key`() {
        val links = dev.terncode.protocol.model.RawJson("""[{"host":"h","repository":"O/R","number":1,"url":"a"},{"host":"h","repository":"o/r","number":2}]""")
        val thread = thread(""","pullRequests":${links.text}""")
        val updated = PullRequestLinks.updated(thread, dev.terncode.protocol.model.RawJson("""{"host":"H","repository":"o/r","number":1,"url":"b"}"""))
        assertEquals("""[{"host":"H","repository":"o/r","number":1,"url":"b"},{"host":"h","repository":"o/r","number":2}]""", updated!!.text)
        assertNull(PullRequestLinks.updated(thread, dev.terncode.protocol.model.RawJson("""{"host":"h","repository":"o/r","number":3}""")))
        assertNull(PullRequestLinks.updated(thread(""), links))
    }

    private fun thread(more: String) =
        reducer(snapshot().replace("\"projectId\":\"project-1\"", "\"projectId\":\"project-1\"$more")).data!!.thread

    @Test
    fun `a thread with a link from before there were several gets the new one if it is the same`() {
        val legacy = thread(""","linkedPullRequest":{"projectId":"p","repository":"O/r","number":7,"url":"https://GitHub.com/o/r/pull/7"}""")
        val link = dev.terncode.protocol.model.RawJson("""{"host":"github.com","repository":"o/R","number":7,"url":"u","source":"manual"}""")
        assertEquals("[${link.text}]", PullRequestLinks.updated(legacy, link)!!.text)
        for (other in listOf("\"number\":7" to "\"number\":8", "github.com" to "gitlab.com", "o/R" to "o/x")) {
            assertNull(PullRequestLinks.updated(legacy, dev.terncode.protocol.model.RawJson(link.text.replace(other.first, other.second))), other.second)
        }
        val broken = thread(""","linkedPullRequest":{"repository":"o/r","number":7,"url":"https://["}""")
        assertNull(PullRequestLinks.updated(broken, link))
    }

    @Test
    fun `raw values that are no JSON, as an older cache can hold, change nothing`() {
        val link = dev.terncode.protocol.model.RawJson("""{"host":"h","repository":"o/r","number":1}""")
        for (text in listOf("{", "tru", "[1,]", "", "7")) {
            val raw = dev.terncode.protocol.model.RawJson(text)
            assertNull(PullRequestLinks.updated(thread("").withPullRequests(raw), link), text)
            assertNull(PullRequestLinks.updated(thread("").withPullRequests(dev.terncode.protocol.model.RawJson("[${link.text}]")), raw), text)
        }
    }
}
