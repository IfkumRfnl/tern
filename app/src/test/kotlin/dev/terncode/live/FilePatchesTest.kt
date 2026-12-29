package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class FilePatchesTest {
    private fun stat(lines: Int, from: String? = null) = FileStat("f", from, null, lines, 0, null)

    @Test
    fun `files share a question up to its lines and those that moved ask apart`() {
        val files = listOf(stat(10), stat(20), stat(5, "old"), stat(4_000), stat(1)).withIndex().map { it.index to it.value }
        assertEquals(listOf(listOf(0, 1), listOf(3), listOf(4), listOf(2)), FilePatches.groups(files, together = true))
        assertEquals(5, FilePatches.groups(files, together = false).size)
        assertEquals(32, FilePatches.groupSize(List(50) { stat(1) }))
    }
}
