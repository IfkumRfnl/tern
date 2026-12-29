package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Citations
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull

class CitationsTest {
    /** The offsets count the reply with every run of white space as one, as T3 finds the quote again. */
    @Test fun `a quote is placed in the words as they read and goes into the draft as T3's link`() {
        val text = "Hello   brave\n\nnew world"
        val q = Citations.quote("m", text, 15, 18)!!
        assertEquals(listOf("new", "12", "15", "Hello brave ", " world"), listOf(q.text, "${q.start}", "${q.end}", q.prefix, q.suffix))
        assertEquals(
            "[Assistant quote](t3-citation://v1/env%201/t/m?text=new&start=12&end=15&prefix=Hello+brave+&suffix=+world)",
            Citations.link("env 1", "t", q),
        )
        assertNull(Citations.quote("m", text, 5, 8))
    }

    /** T3 collectMobileAssistantTextSelectors: words chosen in place are found in the reply, each place they stand. */
    @Test fun `chosen words are found wherever they stand in the reply`() {
        val plain = "The tide is low.\nThe   tide is high."
        val places = Citations.places("m", plain, "tide is")
        assertEquals(listOf(4 to 11, 21 to 28), places.map { it.start to it.end })
        assertEquals(listOf("The ", "The tide is low. The "), places.map { it.prefix })
        assertEquals(emptyList<Any>(), Citations.places("m", plain, "ebb"))
        assertEquals(emptyList<Any>(), Citations.places("m", "a ".repeat(30), "a"))
    }
}
