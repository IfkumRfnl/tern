package dev.terncode.design

import dev.terncode.design.text.ColumnWidths
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ColumnWidthsTest {
    private fun of(least: List<Int>, natural: List<Int>, room: Int) = ColumnWidths.of(least.toIntArray(), natural.toIntArray(), room, 220)

    @Test
    fun `a table is as wide as the screen while its columns can be read so`() {
        assertArrayEquals(intArrayOf(120, 240), of(listOf(100, 200), listOf(100, 200), 360))
        assertArrayEquals(intArrayOf(50, 100), of(listOf(50, 100), listOf(50, 100), 360))
        val (name, words) = of(listOf(132, 88), listOf(340, 900), 345).toList()
        assertEquals(345, name + words)
        assertTrue(name >= 132 && words > 165, "$name $words")
        // One that is short takes no more than it needs.
        assertArrayEquals(intArrayOf(30, 315), of(listOf(30, 88), listOf(30, 2000), 345))
        assertArrayEquals(intArrayOf(90, 255), of(listOf(88, 88), listOf(90, 2000), 345))
    }

    @Test
    fun `columns that do not fit keep their words and move sideways`() {
        assertArrayEquals(intArrayOf(220, 220, 220, 220, 40), of(listOf(88, 88, 88, 88, 40), listOf(500, 500, 500, 500, 40), 345))
    }

    @Test
    fun `a long name in a cell does not push the other columns away`() {
        assertEquals(132, ColumnWidths.least(400, 300, 88, 132))
        assertEquals(88, ColumnWidths.least(400, 40, 88, 132))
        assertEquals(20, ColumnWidths.least(20, 20, 88, 132))
    }
}
