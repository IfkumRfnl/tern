package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.list.Folds
import dev.terncode.feature.inbox.list.InboxItem
import dev.terncode.feature.inbox.list.presentInbox
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.CaptainMark
import dev.terncode.feature.inbox.model.GroupDiff
import dev.terncode.feature.inbox.model.GroupIcon
import dev.terncode.feature.inbox.model.GroupIconKind
import dev.terncode.feature.inbox.model.GroupOutline
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSection
import dev.terncode.feature.inbox.model.RowGroup
import dev.terncode.feature.inbox.model.ThreadGroups
import dev.terncode.feature.inbox.model.buildSections
import dev.terncode.feature.inbox.sync.StoredRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/** T3's Thread groups in the home list (threadGroups.ts and threadListLayout.ts at bd8b92385). */
class ThreadGroupsTest {
    private fun grouped(row: InboxRow, group: RowGroup?): InboxRow =
        InboxRow(row.key, row.project, row.title, row.place, row.time, row.line, row.marks.copy(group = group), row.request, row.status, row.syncing)

    private val review = RowGroup("review", "Review bugs")
    private val other = RowGroup("other", "Other")

    private fun InboxSection.ids() = rows.map { it.key.threadId }

    @Test
    fun `groups lead the active threads, and each says what differs between its own`() {
        val rows = listOf(
            testRow("a", at = 900),
            grouped(testRow("g1", at = 800), review),
            testRow("b", at = 700),
            grouped(testRow("o1", at = 600, env = "e2"), other),
            grouped(testRow("g2", at = 500, env = "e2"), review),
            grouped(testRow("g3", at = 100), review),
        )
        val recent = ThreadGroups.sections(buildSections(rows), setOf("e1", "e2")).single()
        val far = GroupDiff(environment = true, project = true)
        assertEquals(listOf("g1", "g2", "g3", "o1", "a", "b"), recent.ids(), "joined across machines by id")
        assertEquals(
            listOf(GroupOutline("Review bugs  ·  3", false, diff = far), GroupOutline(null, false, diff = far), GroupOutline(null, true, diff = far), GroupOutline("Other  ·  1", true), null, null),
            recent.outlines,
        )
    }

    @Test
    fun `captains stand above the other active threads, and one in a group brings the group along`() {
        fun captain(row: InboxRow) = InboxRow(row.key, row.project, row.title, row.place, row.time, row.line, row.marks.copy(captain = CaptainMark()), row.request, row.status, row.syncing)
        val rows = listOf(
            testRow("new", at = 900), grouped(testRow("g", at = 850), other), captain(testRow("old captain", at = 300)),
            captain(grouped(testRow("grouped captain", at = 200), review)), grouped(testRow("member", at = 100), review), testRow("pinned", at = 1, pinned = true),
        )
        assertEquals(listOf("pinned", "grouped captain", "member", "old captain", "g", "new"), ThreadGroups.sections(buildSections(rows), setOf("e1")).single().ids())
    }

    @Test
    fun `a pinned member keeps its group among the pinned, and sections group on their own`() {
        val rows = listOf(
            testRow("a", at = 900),
            grouped(testRow("g1", at = 800), review),
            grouped(testRow("p", at = 100, pinned = true), review),
            testRow("q", at = 50, pinned = true),
            grouped(testRow("s", Bucket.Settled, at = 700), review),
        )
        val sections = ThreadGroups.sections(buildSections(rows), setOf("e1"))
        assertEquals(listOf("p", "g1", "q", "a"), sections.first { it.bucket == Bucket.Recent }.ids())
        assertEquals("Review bugs  ·  2", sections.first { it.bucket == Bucket.Recent }.outlines!![0]!!.heading)
        assertEquals(listOf(GroupOutline("Review bugs  ·  1", true)), sections.first { it.bucket == Bucket.Settled }.outlines, "settled stays a decision of each thread")
    }

    @Test
    fun `the heading is a row of its own that holds the group's threads, and each thread stays its own row`() {
        val rows = listOf(testRow("a", at = 900), grouped(testRow("g1", at = 800), review), testRow("b", at = 700), grouped(testRow("g2", at = 100), review))
        val items = presentInbox(ThreadGroups.sections(buildSections(rows), setOf("e1")), Folds())
        val head = items.filterIsInstance<InboxItem.Group>().single().head
        assertEquals("Review bugs  ·  2", head.heading)
        assertEquals(listOf("g1", "g2"), head.members.map { it.key.threadId }, "its swipe and menu act on all of them")
        val listed = items.filterIsInstance<InboxItem.Row>()
        assertEquals(listOf("g1", "g2", "a", "b"), listed.map { it.row.key.threadId })
        assertEquals(listOf(GroupOutline(null, false, first = true), GroupOutline(null, true), null, null), listed.map { it.outline })
        assertEquals(items.indexOf(listed[0]) - 1, items.indexOf(items.filterIsInstance<InboxItem.Group>().single()), "right above its first thread")
    }

    @Test
    fun `a folded group keeps its heading, and folding in a shelf leaves the group above as it is`() {
        val rows = listOf(grouped(testRow("g1", at = 800), review), testRow("b", at = 700), grouped(testRow("s", Bucket.Settled, at = 100), review))
        val sections = ThreadGroups.sections(buildSections(rows), setOf("e1"))
        val folded = ThreadGroups.toggleFold(emptySet(), Bucket.Recent, "review")
        val items = presentInbox(sections, Folds(groups = folded))
        assertEquals(listOf("b"), items.filterIsInstance<InboxItem.Row>().map { it.row.key.threadId })
        assertEquals(listOf(true), items.filterIsInstance<InboxItem.Group>().map { it.head.folded })
        assertEquals(listOf(true, false), listOf(Bucket.Settled, Bucket.NeedsYou).map { ThreadGroups.isFolded(it, "review", folded) }, "a shelf starts folded; what asks never is")
        assertEquals(emptySet<String>(), ThreadGroups.toggleFold(folded, Bucket.Recent, "review"))
    }

    @Test
    fun `an edit changes only what the user changed, and the icon outlives the store`() {
        val icon = GroupIcon(GroupIconKind.Lucide, "rocket", "green")
        val live = RowGroup("review", "Renamed elsewhere")
        assertEquals(RowGroup("review", "Renamed elsewhere", icon), ThreadGroups.edited(live, review, review.copy(icon = icon)))
        assertNull(ThreadGroups.edited(live, review, review))
        val row = grouped(testRow("a", at = 5), review.copy(icon = icon))
        assertEquals(icon, StoredRow.decode("e1", "a", "T", Bucket.Recent.ordinal.toLong(), false, StoredRow.encode(row), 9)!!.marks.group!!.icon)
    }

    @Test
    fun `nothing is grouped while the machine's beta is off`() {
        val rows = listOf(testRow("a", at = 900), grouped(testRow("g1", at = 800), review), testRow("b", at = 700), grouped(testRow("g2", at = 100), review))
        val sections = buildSections(rows)
        assertSame(sections, ThreadGroups.sections(sections, emptySet()))
        assertSame(sections, ThreadGroups.sections(sections, setOf("e2")))
        assertEquals(listOf("a", "g1", "b", "g2"), sections.single().ids())
    }
}
