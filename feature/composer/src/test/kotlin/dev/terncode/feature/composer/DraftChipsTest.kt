package dev.terncode.feature.composer

import dev.terncode.feature.composer.field.DraftChips
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DraftChipsTest {
    private val href = "t3-citation://v1/e/t/m?text=low+tide&start=4&end=12&prefix=The+&suffix="

    /** What is sent: the quote's link with T3's `comment`, set, changed or taken away, the rest as it was. */
    @Test fun `a comment goes into the quote's link and out again`() {
        val with = DraftChips.withComment(href, " Why  this? ")
        assertEquals("$href&comment=Why++this%3F", with)
        assertEquals("Why  this?", DraftChips.comment(with))
        assertEquals("$href&comment=No", DraftChips.withComment(with, "No"))
        assertEquals(href, DraftChips.withComment(with, "  "))
    }

    /** The field shows each link as its label: where the chips stand in the words shown decides what a tap opens. */
    @Test fun `chips are found with their place in the shown words`() {
        val text = "See ${DraftChips.quoteLink(href)} and [Plan](t3-context://v1/file/abc) now"
        val chips = DraftChips.of(text)
        assertEquals(listOf("low tide", "Plan"), chips.map { it.label })
        assertEquals(4, chips[0].shownStart)
        assertEquals(4 + " low tide ".length, chips[0].shownEnd)
        assertEquals(chips[0].shownEnd + " and ".length, chips[1].shownStart)
        assertEquals(text.indexOf(" now"), chips[1].end)
    }
}
