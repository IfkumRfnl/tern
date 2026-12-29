// Cases after T3 Code apps/mobile/src/features/threads/ThreadDetailScreen.tsx and threadMessageJump.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread

import dev.terncode.feature.thread.fake.Make
import dev.terncode.feature.thread.model.JumpStep
import dev.terncode.feature.thread.model.Landed
import dev.terncode.feature.thread.model.MessageJump
import dev.terncode.feature.thread.model.RenderList
import dev.terncode.feature.thread.model.Shown
import dev.terncode.feature.thread.view.Earlier
import dev.terncode.feature.thread.view.ThreadJumps
import dev.terncode.feature.thread.view.ViewChange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A message search pick opens its thread at that message, however far back it is. */
class JumpTest {
    private val all = listOf(ViewChange.EVERYTHING)
    private val turn = listOf(Make.user("1", "Go"), Make.agent("2", "Looking first."), Make.command("3", "ls"), Make.agent("5", "All done."))
    private val over = Make.run("run-1", "completed", "completedAt" to "2026-06-20T10:00:46.000Z")

    private fun list(rows: List<dev.terncode.protocol.model.TimelineRow> = turn): RenderList = timeline(folds = true).apply(TestView(rows, runs = listOf(over)), all).list

    @Test
    fun `a message that is shown is landed on at once`() {
        val jump = MessageJump().apply { start("msg-5") }
        assertEquals(JumpStep.Land(2), jump.next(list(), Earlier(more = true), ready = true))
        assertNull(jump.target)
        assertEquals(JumpStep.Done, jump.next(list(), Earlier(), ready = true))
    }

    @Test
    fun `nothing happens before the thread is live`() {
        val jump = MessageJump().apply { start("msg-5") }
        assertEquals(JumpStep.Wait, jump.next(RenderList.EMPTY, Earlier(more = true), ready = false))
        assertEquals("msg-5", jump.target)
    }

    @Test
    fun `a message a fold hides opens its fold, and is landed on`() {
        val jump = MessageJump().apply { start("msg-2") }
        val folded = list()
        assertEquals(JumpStep.Open("f:run-1"), jump.next(folded, Earlier(), ready = true))
        val shown = Shown()
        shown.toggleFold("f:run-1")
        assertEquals(JumpStep.Land(2), jump.next(shown.of(folded), Earlier(), ready = true))
    }

    @Test
    fun `an older message is loaded through, waited for, and let go when there is no more or a page fails`() {
        val jump = MessageJump().apply { start("msg-old") }
        assertEquals(JumpStep.Load("msg-old"), jump.next(list(), Earlier(more = true), ready = true))
        assertEquals(JumpStep.Wait, jump.next(list(), Earlier(more = true, loading = true), ready = true))
        val older = listOf(Make.user("old", "Earlier words", "runId" to "run-0")) + turn
        assertEquals(JumpStep.Land(0), jump.next(list(older), Earlier(), ready = true))
        jump.start("msg-gone")
        assertEquals(JumpStep.Done, jump.next(list(), Earlier(more = false), ready = true))
        assertNull(jump.target)
        jump.start("msg-gone")
        assertEquals(JumpStep.Done, jump.next(list(), Earlier(more = true, error = "History did not advance."), ready = true))
    }

    @Test
    fun `a request is the thread's, is taken once, and lapses when its thread never showed`() {
        ThreadJumps.request("env", "t1", "msg-1", now = 1_000)
        assertFalse(ThreadJumps.waits("env", "t2"))
        assertTrue(ThreadJumps.waits("env", "t1"))
        assertNull(ThreadJumps.take("env", "t2", now = 1_000))
        assertEquals("msg-1", ThreadJumps.take("env", "t1", now = 2_000))
        assertNull(ThreadJumps.take("env", "t1", now = 2_000))
        ThreadJumps.request("env", "t1", "msg-1", now = 1_000)
        assertNull(ThreadJumps.take("env", "t1", now = 31_000))
        assertFalse(ThreadJumps.waits("env", "t1"))
    }

    @Test
    fun `the message landed on is lit, and the light goes out in a second and a half`() {
        val landed = Landed("e", at = 1_000_000_000L)
        assertEquals(0f, landed.progress(1_000_000_000L))
        assertEquals(0.5f, landed.progress(1_750_000_000L), 0.001f)
        assertEquals(1f, landed.progress(9_000_000_000L))
        assertEquals(Landed.MOST, Landed.alpha(0f))
        assertEquals(0f, Landed.alpha(1f))
        assertTrue(Landed.alpha(0.5f) < Landed.MOST / 2)
    }
}
