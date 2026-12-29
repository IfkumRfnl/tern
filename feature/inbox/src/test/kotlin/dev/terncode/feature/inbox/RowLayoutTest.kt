package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.RowItem
import dev.terncode.feature.inbox.model.RowLayout
import dev.terncode.feature.inbox.model.RowLineAt
import dev.terncode.feature.inbox.model.SwipeAct
import dev.terncode.feature.inbox.model.SwipeChoice
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** T3's thread row layouts and swipe choices (threadRowLayout.ts, threadListLayout.ts at bd8b92385). */
class RowLayoutTest {
    private fun RowLayout.items(line: RowLineAt) = this[line].map { it.item }

    @Test
    fun `a dragged item lands before the one it was dropped at`() {
        fun RowLayout.items(at: RowLineAt) = this[at].map { it.item }
        val top = listOf(RowItem.ProjectIcon, RowItem.Title, RowItem.Time)
        assertEquals(top, RowLayout.DEFAULT.items(RowLineAt.Top))
        assertEquals(listOf(RowItem.Title, RowItem.ProjectIcon, RowItem.Time), RowLayout.DEFAULT.drop(RowLineAt.Top, 0, RowLineAt.Top, 2).items(RowLineAt.Top), "to the right on its own line")
        assertEquals(top, RowLayout.DEFAULT.drop(RowLineAt.Top, 0, RowLineAt.Top, 1).items(RowLineAt.Top), "where it was")
        assertEquals(RowItem.Time, RowLayout.DEFAULT.drop(RowLineAt.Top, 2, RowLineAt.Bottom, 0).items(RowLineAt.Bottom).first())
        assertEquals(RowItem.Time, RowLayout.DEFAULT.drop(RowLineAt.Top, 2, RowLineAt.Bottom, null).items(RowLineAt.Bottom).last())
    }

    @Test
    fun `an agent's layout keeps every item and the title, and comes back as it was written`() {
        val layout = RowLayout.of(Json.parseToJsonElement("""{"top":["branch:compact","unknown"],"hidden":["title","time"]}"""))
        assertEquals("compact", layout[RowLineAt.Top].first { it.item == RowItem.Branch }.form)
        assertEquals(RowLineAt.Middle, layout.title, "a row cannot hide its title")
        assertEquals(RowItem.entries.toSet() - RowItem.Spacer, RowLineAt.entries.flatMap { layout.items(it) }.toSet() - RowItem.Spacer)
        assertEquals(layout, RowLayout.of(layout.json()))
        assertEquals(RowLayout.DEFAULT, RowLayout.of(RowLayout.DEFAULT.json()))
    }

    @Test
    fun `a line with nothing but the provider folds and the provider joins the title`() {
        val fits = RowLayout.DEFAULT
        val lines = fits.resolve(null) { it.item == RowItem.Title || it.item == RowItem.Agents }
        assertNull(lines[RowLineAt.Bottom])
        assertEquals(RowItem.Agents, lines.getValue(RowLineAt.Top)!!.last().item)
        assertEquals(RowLayout.DEFAULT[RowLineAt.Bottom], RowLayout.DEFAULT.copy(sameHeight = true).resolve(null) { false }[RowLineAt.Bottom], "rows of one height keep it")
    }

    @Test
    fun `only a layout set after the last change here is taken`() {
        val sets = listOf("2026-12-01T00:00:00Z" to null, "2026-12-03T00:00:00Z" to null)
        assertEquals("2026-12-03T00:00:00Z", RowLayout.newest(sets, "2026-12-02T00:00:00Z")?.first)
        assertNull(RowLayout.newest(sets, "2026-12-03T00:00:00Z"))
    }

    @Test
    fun `the two swipe buttons are never the same, and a full swipe never does the second one's work`() {
        assertEquals(SwipeChoice(SwipeAct.Snooze, SwipeAct.Settle), SwipeChoice().full(SwipeAct.Snooze))
        val choice = SwipeChoice(SwipeAct.Unread, SwipeAct.Pin)
        assertEquals(choice, SwipeChoice.of(choice.code()))
        assertEquals(null to SwipeAct.Pin, choice.of(testRow("a")), "it cannot be marked unread")
        assertEquals(SwipeAct.Settle to null, choice.of(testRow("z", Bucket.Snoozed)), "a snoozed row wakes")
    }
}
