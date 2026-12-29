package dev.terncode.feature.inbox

import androidx.compose.foundation.lazy.LazyListState
import dev.terncode.feature.inbox.list.Folds
import dev.terncode.feature.inbox.list.InboxItem
import dev.terncode.feature.inbox.list.InboxListState
import dev.terncode.feature.inbox.list.Slice
import dev.terncode.feature.inbox.list.movesAnswers
import dev.terncode.feature.inbox.list.presentInbox
import dev.terncode.feature.inbox.list.staysPut
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.buildSections
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private fun asking(id: String, request: String = "r-$id", at: Long = 1000) =
    testRow(id, Bucket.NeedsYou, at, request = RowRequest(request, RequestKind.Command, "ls"), line = RowLine(LineKind.Code, "ls"))

private fun present(vararg rows: InboxRow, folds: Folds = Folds(), older: Int = 0) = presentInbox(buildSections(rows.toList(), older = older), folds)

private fun state(vararg rows: InboxRow) = InboxState(sections = buildSections(rows.toList()))

class PresentTest {
    @Test
    fun `headers, the card in slices, shut folds`() {
        val items = present(asking("a", at = 3), asking("b", at = 2), asking("c", at = 1), testRow("w", Bucket.Working), testRow("r"), testRow("s", Bucket.Settled))
        assertEquals(
            listOf("header-NeedsYou", "e1:a", "e1:b", "e1:c", "space", "e1:r", "fold-Working", "e1:w", "fold-Settled"),
            items.map { it.key },
        )
        assertEquals(listOf(Slice.First, Slice.Middle, Slice.Last, null, null), items.filterIsInstance<InboxItem.Row>().map { it.slice })
        assertEquals(Slice.Only, (present(asking("a"))[1] as InboxItem.Row).slice)
        assertTrue((items[0] as InboxItem.Header).top)
        assertFalse((items[4] as InboxItem.Space).top)
    }

    @Test
    fun `what is there to be looked at has no name, and only the first fold has room above it`() {
        val items = present(testRow("a"), testRow("w", Bucket.Working), testRow("z", Bucket.Snoozed), testRow("s", Bucket.Settled))
        assertTrue((items[0] as InboxItem.Space).top)
        assertTrue(items.none { it is InboxItem.Header })
        assertEquals(listOf(true, false, false), items.filterIsInstance<InboxItem.Fold>().map { it.gap })
    }

    @Test
    fun `what works can be folded, and alone it is no empty inbox`() {
        val rows = arrayOf(testRow("w", Bucket.Working), testRow("s", Bucket.Settled))
        assertEquals(listOf("fold-Working", "e1:w", "fold-Settled"), present(*rows).map { it.key })
        assertEquals(listOf("fold-Working", "fold-Settled"), present(*rows, folds = Folds().toggle(Bucket.Working)).map { it.key })
        val list = InboxListState(InboxState(sections = buildSections(rows.toList()), workingOpen = false), LazyListState())
        assertEquals(listOf("fold-Working", "fold-Settled"), list.items.map { it.key }, "as it was left")
        assertFalse(present(*rows).filterIsInstance<InboxItem.Fold>().first().gap)
    }

    /** The thread that shapes rows while the app starts does the ones the first frame shows, in their order. */
    @Test
    fun `the first rows are those outside the folds`() {
        val sections = buildSections(
            listOf(testRow("s", Bucket.Settled), testRow("z", Bucket.Snoozed), testRow("r"), testRow("w", Bucket.Working), asking("a")),
        )
        assertEquals(listOf("a", "r", "w"), firstRows(sections).map { it.key.threadId })
        assertEquals(14, firstRows(buildSections((1..40).map { testRow("r$it") })).size)
        assertEquals(emptyList<InboxRow>(), firstRows(emptyList()))
    }

    @Test
    fun `nothing to do shows the empty inbox above the folds`() {
        assertEquals(listOf("empty", "fold-Settled"), present(testRow("s", Bucket.Settled)).map { it.key })
        assertEquals(listOf("empty"), present().map { it.key })
    }

    @Test
    fun `settled opens ten at a time and offers older ones`() {
        val rows = (1..12).map { testRow("s$it", Bucket.Settled, it.toLong()) }.toTypedArray()
        val open = present(*rows, folds = Folds(settled = true), older = 5)
        assertEquals(10, open.count { it is InboxItem.Row })
        assertEquals("load-older", open.last().key)
        assertEquals(17, (open.first { it is InboxItem.Fold } as InboxItem.Fold).count)
        val all = present(*rows, folds = Folds(settled = true, settledShown = 35))
        assertEquals(12, all.count { it is InboxItem.Row })
        assertFalse(all.any { it is InboxItem.LoadOlder })
    }

    @Test
    fun `keys are unique`() {
        val items = present(asking("a"), testRow("b"), testRow("z", Bucket.Snoozed), testRow("s", Bucket.Settled), folds = Folds(true, true))
        assertEquals(items.size, items.map { it.key }.toSet().size)
    }
}

class FingerTest {
    @Test
    fun `nothing moves under a finger, and the last state is taken over when it lifts`() {
        val list = InboxListState(state(asking("a"), testRow("b")), LazyListState())
        list.touched(true)
        list.offer(state(asking("new", at = 5000), asking("a"), testRow("b")))
        list.offer(state(asking("a")))
        assertEquals(listOf("header-NeedsYou", "e1:a", "space", "e1:b"), list.items.map { it.key })
        list.lifted() // still down
        assertEquals(4, list.items.size)
        list.touched(false)
        list.lifted()
        assertEquals(listOf("header-NeedsYou", "e1:a"), list.items.map { it.key })
    }

    @Test
    fun `a finger that comes down just after rows moved opens nothing`() {
        var now = 10_000L
        val list = InboxListState(state(testRow("a", at = 2000), testRow("b", at = 1000)), LazyListState()) { now }
        list.touched(true)
        assertTrue(list.aimed())
        list.touched(false)
        list.offer(state(testRow("a", at = 2000), testRow("b", at = 3000)))
        now += 150
        list.touched(true)
        assertFalse(list.aimed())
        list.touched(false)
        now += 400
        list.touched(true)
        assertTrue(list.aimed())
        list.touched(false)
        // Words that change move nothing.
        list.offer(state(testRow("a", at = 2000, line = RowLine(LineKind.Plain, "New")), testRow("b", at = 3000)))
        now += 10
        list.touched(true)
        assertTrue(list.aimed())
    }

    @Test
    fun `words may change under a finger, a request may not`() {
        val list = InboxListState(state(asking("a"), testRow("b")), LazyListState())
        list.touched(true)
        list.offer(state(asking("a"), testRow("b", line = RowLine(LineKind.Plain, "Other words"))))
        assertEquals("Other words", (list.items.last() as InboxItem.Row).row.line.text)
        list.offer(state(asking("a", request = "another"), testRow("b")))
        assertEquals("r-a", (list.items[1] as InboxItem.Row).row.request?.id)
        list.touched(false)
        list.lifted()
        assertEquals("another", (list.items[1] as InboxItem.Row).row.request?.id)
    }

    @Test
    fun `the buttons wait again when their row moves, changes or appears, and only then`() {
        val list = InboxListState(state(asking("a", at = 1000)), LazyListState())
        assertEquals(0, list.guardRound)
        list.offer(state(asking("a", at = 1000), testRow("b")))
        assertEquals(0, list.guardRound, "a row below moves nothing")
        list.offer(state(asking("a", at = 1000), asking("above", at = 2000), testRow("b")))
        assertEquals(1, list.guardRound, "a row above")
        list.offer(state(asking("a", request = "other", at = 1000), asking("above", at = 2000)))
        assertEquals(2, list.guardRound, "another request")
        list.offer(state(testRow("b")))
        assertEquals(2, list.guardRound, "no buttons left")
    }

    @Test
    fun `rules in pairs`() {
        val one = present(asking("a"), testRow("b"))
        assertTrue(staysPut(one, present(asking("a"), testRow("b", title = "x"))))
        assertFalse(staysPut(one, present(asking("a"))))
        assertFalse(staysPut(one, present(asking("a", request = "q"), testRow("b"))))
        assertFalse(movesAnswers(one, present(asking("a"))))
        assertTrue(movesAnswers(one, present(asking("a"), asking("c", at = 1), testRow("b"))))
        assertFalse(movesAnswers(present(testRow("x")), one.drop(99)))
    }

    @Test
    fun `an opened fold tells where it is`() {
        val list = InboxListState(state(testRow("a"), testRow("z", Bucket.Snoozed), testRow("s", Bucket.Settled)), LazyListState())
        assertEquals(2, list.toggle(Bucket.Snoozed)?.index)
        assertEquals(null, list.toggle(Bucket.Snoozed))
        assertEquals(0, list.toggle(Bucket.Settled)?.gap)
    }
}
