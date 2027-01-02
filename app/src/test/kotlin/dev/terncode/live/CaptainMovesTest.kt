package dev.terncode.live

import dev.terncode.feature.inbox.model.ThreadKey
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CaptainMovesTest {
    private val captain = ThreadKey("home", "captain")
    private val told = ArrayList<String>()

    private fun paths(link: Boolean, linked: (String) -> Linked) = object : CaptainPaths {
        private var isLinked = false
        override suspend fun assign(thread: ThreadKey, move: CaptainMove): String? = null.also { told += "assign ${thread.threadId}" }
        override suspend fun moveLinked(thread: ThreadKey, move: CaptainMove) = if (isLinked) Linked(true) else linked(thread.threadId)
        override suspend fun offerLink(captainOn: String, threadOn: String) = link.also { isLinked = it; told += "link $captainOn $threadOn" }
    }

    @Test
    fun `threads that lack a link are asked about once, then go again`() {
        val threads = listOf(ThreadKey("away", "a"), ThreadKey("home", "b"), ThreadKey("away", "c"))
        val lacking = { _: String -> Linked(false, "no link", needsLink = true) }
        assertEquals(List(3) { Moved.Done }, runBlocking { CaptainMoves.send(threads, CaptainMove(captain, true), paths(link = true, lacking)) })
        assertEquals(listOf("assign b", "link home away"), told)
        assertEquals(listOf(Moved.Declined, Moved.Done, Moved.Declined), runBlocking { CaptainMoves.send(threads, CaptainMove(captain, true), paths(link = false, lacking)) })
    }

    @Test
    fun `a thread is taken back on its own machine when the captain's cannot tell it`() {
        val back = CaptainMove(captain, takes = false)
        assertEquals(listOf(Moved.Done), runBlocking { CaptainMoves.send(listOf(ThreadKey("away", "a")), back, paths(link = true) { Linked(false, "off") }) })
        assertEquals(listOf("assign a"), told)
    }

    @Test
    fun `a draft is a captain's until it is sent, and again when its words come back`() {
        val file = Files.createTempDirectory("captain").resolve("draft").toFile()
        CaptainDraft(WholeFile(file)).run {
            arm(true)
            left("m1", asCaptain = true)
            assertFalse(isArmed)
            left("m2", asCaptain = false)
        }
        CaptainDraft(WholeFile(file)).run {
            back("m2")
            assertFalse(isArmed)
            back("m1")
            assertTrue(isArmed)
        }
    }
}
