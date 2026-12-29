package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.LinkStatus
import dev.terncode.feature.inbox.model.MachineLink
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.row.Machine
import dev.terncode.feature.inbox.row.RowChoice
import dev.terncode.feature.inbox.row.buttonsKey
import dev.terncode.feature.inbox.row.requestShows
import dev.terncode.feature.inbox.sync.StoredRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What a row says about an answer, and when it has buttons. */
class RowAnswerTest {
    private val live = Machine("Studio", 0, online = true, live = true)

    private fun row(request: RowRequest?) = InboxRow(
        ThreadKey("env", "t"), RowProject("env", "p", "reef", "r", 0), "T", RowPlace(Bucket.NeedsYou, 1), RowTime(1), RowLine(LineKind.Code, "ls"), RowMarks(ProviderMark.Claude), request,
    )

    private fun shows(phase: AnswerPhase, machine: Machine? = live, allow: Boolean = true, fits: Boolean = true) = requestShows(RowAnswer(phase, allow, 1), machine, fits)

    @Test
    fun `no button while an answer stands, and only the machine's word is called allowed or denied`() {
        val words = mapOf(
            AnswerPhase.Going to "Allowing…", AnswerPhase.Given to "Allowed", AnswerPhase.Waiting to "Waiting for Studio",
            AnswerPhase.NotConfirmed to "Not confirmed", AnswerPhase.Over to "Answered",
        )
        for ((phase, text) in words) for (machine in listOf(live, live.copy(live = false), live.copy(online = false, live = false))) {
            val s = shows(phase, machine)
            assertEquals(text to RowChoice.Nothing, s.words to s.choice, phase.name)
            assertEquals(phase == AnswerPhase.Given, s.mark == true, "a tick is the machine's")
        }
        assertEquals("Denying…" to "Denied", shows(AnswerPhase.Going, allow = false).words to shows(AnswerPhase.Given, allow = false).words)
        assertEquals(false, shows(AnswerPhase.Given, allow = false).mark)
        assertEquals(1, AnswerPhase.entries.count { RowAnswer(it, true).words("x") == "Allowed" })
        assertEquals(1, AnswerPhase.entries.count { RowAnswer(it, false).words("x") == "Denied" })
    }

    @Test
    fun `what did not get through is said next to the buttons`() {
        for ((phase, text) in mapOf(AnswerPhase.Open to "", AnswerPhase.NotSent to "Not sent", AnswerPhase.NotDelivered to "Not delivered", AnswerPhase.Refused to "Refused")) {
            assertEquals(text to RowChoice.DenyAllow, shows(phase).let { it.words to it.choice })
            assertEquals(RowChoice.DenyReview, shows(phase, fits = false).choice)
        }
    }

    @Test
    fun `a row of a machine that is away or behind is looked at and not answered`() {
        assertEquals("Waiting for Studio" to RowChoice.Review, shows(AnswerPhase.Open, live.copy(online = false, live = false)).let { it.words to it.choice })
        assertEquals("Catching up" to RowChoice.Review, shows(AnswerPhase.NotSent, live.copy(live = false)).let { it.words to it.choice })
        assertEquals(RowChoice.Review, shows(AnswerPhase.Open, null).choice)
        assertTrue(MachineLink(LinkStatus.Online).live)
        assertFalse(MachineLink(LinkStatus.Online, behind = true).live || MachineLink(LinkStatus.Connecting).live || MachineLink(LinkStatus.Offline).live)
    }

    @Test
    fun `a tap is said at once, once, and then the row's word counts`() {
        val taps = RowTaps()
        val asks = RowRequest("q", RequestKind.Command, "ls")
        assertNull(taps.tap(row(null), true))
        val tap = taps.tap(row(asks), true)!!
        assertEquals(RowAnswer(AnswerPhase.Going, true, tap), taps.answer(row(asks)))
        assertNull(taps.tap(row(asks), false), "the second of two taps")
        // The row has heard of it, and nothing stands: it can be answered again, without any time passing.
        val failed = row(asks.copy(answer = RowAnswer(AnswerPhase.NotSent, true, tap)))
        assertEquals(AnswerPhase.NotSent, taps.answer(failed).phase)
        val second = taps.tap(failed, false)!!
        assertTrue(second > tap)
        assertEquals(RowAnswer(AnswerPhase.Going, false, second), taps.answer(failed))
        // Another answer stands: the row says which.
        val stands = row(asks.copy(answer = RowAnswer(AnswerPhase.Going, true, second)))
        assertEquals(true, taps.answer(stands).allow)
        assertNull(taps.tap(stands, false))
        // Another request knows nothing of it.
        assertEquals(RowAnswer(), taps.answer(row(RowRequest("q2", RequestKind.Command, "ls"))))
        // A new one of the window goes on counting.
        assertTrue(RowTaps().tap(row(asks), true)!! > second)
    }

    @Test
    fun `other words or another choice are another pair of buttons`() {
        val asks = RowRequest("q", RequestKind.Command, "ls")
        val key = buttonsKey(asks, RowChoice.DenyAllow)
        for (other in listOf(asks.copy(id = "q2"), asks.copy(kind = RequestKind.Other), asks.copy(command = "rm"), asks.copy(command = null))) {
            assertNotEquals(key, buttonsKey(other, RowChoice.DenyAllow))
            assertFalse(asks.asksAs(other))
        }
        assertNotEquals(key, buttonsKey(asks, RowChoice.DenyReview), "Review does not become Allow under a finger")
        assertEquals(key, buttonsKey(asks.copy(answer = RowAnswer(AnswerPhase.NotSent)), RowChoice.DenyAllow))
        assertTrue(asks.asksAs(asks.copy(answer = RowAnswer(AnswerPhase.NotSent))))
    }

    @Test
    fun `what became of an answer is not kept for the next start`() {
        val line = StoredRow.encode(row(RowRequest("q", RequestKind.Command, "ls", RowAnswer(AnswerPhase.Given, true, 7))))
        val back = StoredRow.decode("env", "t", "T", 0, false, line, 1)!!
        assertEquals(RowRequest("q", RequestKind.Command), back.request)
    }
}
