package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.PendingFacts
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.RunFacts
import dev.terncode.feature.inbox.model.ShelfFacts
import dev.terncode.feature.inbox.model.ThreadFacts
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.bucketOf
import dev.terncode.feature.inbox.model.buildSections
import dev.terncode.feature.inbox.model.canSnooze
import dev.terncode.feature.inbox.model.keepIdentity
import dev.terncode.feature.inbox.model.sortKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal fun testRow(
    id: String,
    bucket: Bucket = Bucket.Recent,
    at: Long = 1000,
    title: String = id,
    pinned: Boolean = false,
    env: String = "e1",
    request: RowRequest? = null,
    line: RowLine = RowLine(LineKind.Plain, "Done"),
): InboxRow {
    val time = RowTime(at, if (bucket == Bucket.Working) at else 0, if (bucket == Bucket.Snoozed) at else 0)
    return InboxRow(
        ThreadKey(env, id), RowProject(env, "p", "harbor-api", "h", 0), title,
        RowPlace(bucket, sortKey(bucket, time), pinned), time, line, RowMarks(ProviderMark.Claude), request,
    )
}

private fun List<dev.terncode.feature.inbox.model.InboxSection>.ids(b: Bucket) =
    first { it.bucket == b }.rows.map { it.key.threadId }

class SectionsTest {
    @Test
    fun `sections come in their order and empty ones are left out`() {
        val all = Bucket.entries.reversed().map { testRow("t$it", it) }
        assertEquals(listOf(Bucket.NeedsYou, Bucket.Recent, Bucket.Working, Bucket.Snoozed, Bucket.Settled), buildSections(all).map { it.bucket })
        assertEquals(listOf(Bucket.Working), buildSections(listOf(testRow("w", Bucket.Working))).map { it.bucket })
        assertEquals(emptyList<Bucket>(), buildSections(emptyList()).map { it.bucket })
    }

    @Test
    fun `latest first, pinned on top of recent only`() {
        val rows = listOf(testRow("old", at = 10), testRow("new", at = 30), testRow("pin", at = 5, pinned = true), testRow("mid", at = 20))
        assertEquals(listOf("pin", "new", "mid", "old"), buildSections(rows).ids(Bucket.Recent))
        val settled = listOf(testRow("a", Bucket.Settled, 1, pinned = true), testRow("b", Bucket.Settled, 2))
        assertEquals(listOf("b", "a"), buildSections(settled).ids(Bucket.Settled))
    }

    @Test
    fun `a thread that starts working goes below the ones that run`() {
        val rows = listOf(testRow("second", Bucket.Working, 200), testRow("first", Bucket.Working, 100))
        assertEquals(listOf("first", "second"), buildSections(rows).ids(Bucket.Working))
        assertEquals(listOf("first", "second", "third"), buildSections(rows + testRow("third", Bucket.Working, 300)).ids(Bucket.Working))
    }

    @Test
    fun `the next to wake is first`() {
        val rows = listOf(testRow("later", Bucket.Snoozed, 900), testRow("soon", Bucket.Snoozed, 100))
        assertEquals(listOf("soon", "later"), buildSections(rows).ids(Bucket.Snoozed))
    }

    @Test
    fun `settled counts by when it was settled, else by its last activity`() {
        assertEquals(50, sortKey(Bucket.Settled, RowTime(10), settledAt = 50))
        assertEquals(10, sortKey(Bucket.Settled, RowTime(10)))
    }

    @Test
    fun `ties are ordered by the thread id in plain order, then by machine`() {
        val rows = listOf(testRow("b"), testRow("a", env = "e2"), testRow("a"), testRow("B"))
        val sorted = buildSections(rows).single().rows.map { it.key.text }
        assertEquals(listOf("e1:B", "e1:a", "e2:a", "e1:b"), sorted)
    }

    @Test
    fun `hidden machines are left out and older settled threads only count`() {
        val rows = listOf(testRow("a", env = "e1"), testRow("b", env = "e2"), testRow("s", Bucket.Settled))
        val sections = buildSections(rows, hidden = setOf("e2"), older = 40)
        assertEquals(listOf("a"), sections.ids(Bucket.Recent))
        assertEquals(41, sections.last().total)
        assertEquals(1, sections.last().rows.size)
        assertEquals(7, buildSections(emptyList(), older = 7).single().total)
    }

    @Test
    fun `an unchanged row keeps its object, a changed one does not`() {
        val old = listOf(testRow("a"), testRow("b")).associateBy { it.key }
        val next = keepIdentity(old, listOf(testRow("a"), testRow("b", title = "Other"), testRow("c")))
        assertSame(old.values.first(), next[0])
        assertNotSame(old.values.last(), next[1])
        assertEquals("Other", next[1].title)
        assertEquals(3, next.size)
    }
}

class BucketingTest {
    private val now = 1_000_000L

    private fun bucket(
        pending: PendingFacts = PendingFacts(),
        run: RunFacts = RunFacts(),
        shelf: ShelfFacts = ShelfFacts(),
        gone: Boolean = false,
        visited: Long = 0,
    ) = bucketOf(ThreadFacts(pending, run, shelf, gone, visited), now)

    private val snoozed = ShelfFacts(snoozedAt = now - 100, snoozedUntil = now + 100)

    @Test
    fun `what waits for the user is first`() {
        assertEquals(Bucket.NeedsYou, bucket(PendingFacts(approval = true), RunFacts(active = true)))
        assertEquals(Bucket.NeedsYou, bucket(PendingFacts(question = true)))
        assertEquals(Bucket.NeedsYou, bucket(PendingFacts(guests = 1)))
        assertEquals(Bucket.NeedsYou, bucket(run = RunFacts(limited = true)))
    }

    @Test
    fun `running, else recent`() {
        assertEquals(Bucket.Working, bucket(run = RunFacts(active = true)))
        assertEquals(Bucket.Recent, bucket())
        assertNull(bucket(PendingFacts(approval = true), gone = true))
    }

    @Test
    fun `a failure waits until it has been opened`() {
        val failed = RunFacts(failed = true, failedAt = now - 50)
        assertEquals(Bucket.NeedsYou, bucket(run = failed))
        assertEquals(Bucket.NeedsYou, bucket(run = failed, visited = now - 60))
        assertEquals(Bucket.Recent, bucket(run = failed, visited = now - 40))
    }

    @Test
    fun `settled stays settled while it runs`() {
        assertEquals(Bucket.Settled, bucket(run = RunFacts(active = true), shelf = ShelfFacts(settled = true)))
    }

    @Test
    fun `snoozed until its time, longer than settled`() {
        assertEquals(Bucket.Snoozed, bucket(run = RunFacts(active = true), shelf = snoozed))
        assertEquals(Bucket.Snoozed, bucket(shelf = ShelfFacts(settled = true, snoozedUntil = now + 1)))
        assertEquals(Bucket.Recent, bucket(shelf = ShelfFacts(snoozedUntil = now)))
    }

    @Test
    fun `an approval, a new question or a fresh failure ends a snooze`() {
        assertEquals(Bucket.NeedsYou, bucket(PendingFacts(approval = true), shelf = snoozed))
        assertEquals(Bucket.NeedsYou, bucket(PendingFacts(guests = 2), shelf = snoozed))
        assertEquals(Bucket.NeedsYou, bucket(PendingFacts(question = true, questionAt = now - 50), shelf = snoozed))
        assertEquals(Bucket.NeedsYou, bucket(PendingFacts(question = true), shelf = snoozed))
        assertEquals(Bucket.Snoozed, bucket(PendingFacts(question = true, questionAt = now - 200), shelf = snoozed))
        assertEquals(Bucket.NeedsYou, bucket(run = RunFacts(failed = true, failedAt = now - 50), shelf = snoozed))
        assertEquals(Bucket.Snoozed, bucket(run = RunFacts(failed = true, failedAt = now - 200), shelf = snoozed))
    }

    @Test
    fun `a row with an approval cannot be put away`() {
        assertFalse(testRow("a", Bucket.NeedsYou, request = RowRequest("r", RequestKind.Command, "ls")).canSnooze)
        assertTrue(testRow("a", Bucket.NeedsYou, request = RowRequest("r", RequestKind.Question)).canSnooze)
        assertTrue(testRow("a").canSnooze)
    }

    @Test
    fun `what may stand under a thread that is not loaded yet is not listed`() {
        val rows = listOf(testRow("a", Bucket.Settled, at = 300), testRow("b", Bucket.Settled, at = 200), testRow("c", Bucket.Settled, at = 100))
        val s = buildSections(rows, older = 4, settledFrom = 200).single()
        assertEquals(listOf("a", "b"), s.rows.map { it.key.threadId })
        assertEquals(7, s.total)
    }
}
