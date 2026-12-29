package dev.terncode.live

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

class NewestWinsTest {
    @Test
    fun `what changes while the list is made is shown in the end, however slow the first one is`() {
        var there = "one"
        val shown = java.util.concurrent.CopyOnWriteArrayList<String>()
        val hasRead = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val list = NewestWins {
            val read = there
            hasRead.countDown()
            assertTrue(goOn.await(5, TimeUnit.SECONDS))
            shown += read
        }
        val slow = thread { list.ask() }
        assertTrue(hasRead.await(5, TimeUnit.SECONDS))
        there = "one and two"
        list.ask()
        goOn.countDown()
        slow.join(5_000)
        assertEquals("one and two", shown.last())
        there = "none"
        list.ask()
        assertEquals("none", shown.last())
    }
}
