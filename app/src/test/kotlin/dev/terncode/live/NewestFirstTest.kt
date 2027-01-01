package dev.terncode.live

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NewestFirstTest {
    /** In a fast scroll pictures are opened, fetched and deleted while the oldest are looked for: a sort that read the dates as it went threw, and that ended the app. */
    @Test
    fun `the date of a file is read once, so that it cannot change during the sort`() {
        var reads = 0
        val files = listOf(2L, 4L, 1L, 3L).map { date -> object : File("$date") { override fun lastModified() = date.also { reads++ } } }
        assertEquals(listOf("4", "3", "2", "1"), newestFirst(files.asSequence()).map { it.name })
        assertEquals(files.size, reads)
    }
}
