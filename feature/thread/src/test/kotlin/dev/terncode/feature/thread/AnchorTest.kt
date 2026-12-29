package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.Place
import dev.terncode.feature.thread.model.Standing
import dev.terncode.feature.thread.model.placeAfter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What is read stays where it is when earlier items come in, with the button above the first item. */
class AnchorTest {
    private val seen = listOf(Standing(0, "a", 30), Standing(1, "b", 130), Standing(2, "c", 200))

    private fun place(vararg next: String) = placeAfter(seen, 60, { next.indexOf(it) })

    @Test
    fun `the first item's words stay though the button above them goes`() {
        // The button is from 30 to 90, the words begin at 90.
        assertEquals(Place(2, 90), place("x", "y", "a", "b", "c"))
    }

    @Test
    fun `room that the first item gets above its words is no move of them`() {
        assertEquals(Place(1, 90 - 36), placeAfter(seen, 60, { listOf("x", "a").indexOf(it) }) { old, new -> if (old == 0 && new == 1) 36 else 0 })
    }

    @Test
    fun `nothing moves when the first item is still the first`() = assertEquals(Place(0, 30), place("a", "b", "c", "d"))

    @Test
    fun `an item that became another is stood in for by the next one that is seen`() {
        assertEquals(Place(2, 130), place("x", "a2", "b", "c"))
        assertEquals(Place(1, 200), place("x", "c"))
        assertNull(place("x", "y"))
    }
}
