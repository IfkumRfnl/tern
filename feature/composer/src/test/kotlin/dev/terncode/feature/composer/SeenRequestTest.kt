package dev.terncode.feature.composer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.feature.composer.fake.FakeRequests
import dev.terncode.feature.composer.model.AccessOverride
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalKind
import dev.terncode.feature.composer.model.ApprovalOffer
import dev.terncode.feature.composer.model.ApprovalOption
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.GivenBack
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.QuestionAnswer
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.ReachPhase
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.ThreadReach
import dev.terncode.feature.composer.model.ThreadSide
import dev.terncode.feature.composer.model.answerNotice
import dev.terncode.feature.composer.model.approvalTitle
import dev.terncode.feature.composer.model.hasNoWords
import dev.terncode.feature.composer.request.Guard
import dev.terncode.feature.composer.request.CloseWhenOver
import dev.terncode.feature.composer.request.rememberGuard
import dev.terncode.feature.composer.request.reviewWays
import dev.terncode.feature.composer.request.warnings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** What was seen is what is answered; what was not seen is not. */
class SeenRequestTest {
    private val command = FakeRequests.named("command") as ApprovalRequest
    private val options = FakeRequests.named("options") as ApprovalRequest

    private fun rig(r: PendingRequest, reach: ThreadReach = ThreadReach()) = Rig { it.copy(thread = ThreadSide(request = r, reach = reach)) }

    private fun Rig.now(r: PendingRequest?) {
        source.change { it.copy(thread = it.thread.copy(request = r)) }
        composer.store.send(ComposerAction.FreshSession)
    }

    private val Rig.answers get() = heard<ComposerAction.Answer>()

    /** Everything that an answer agrees to makes another request, under the same id. */
    private val changed = listOf(
        command.copy(text = "rm -rf /"), command.copy(kind = ApprovalKind.Permission), command.copy(why = "Another reason"),
        command.copy(offer = ApprovalOffer(listOf(ApprovalOption(Decision.Accept, "Allow for ever")))), command.copy(offer = ApprovalOffer(live = false)),
        command.copy(offer = ApprovalOffer(override = AccessOverride.AskRule)), command.copy(id = "other"),
    )

    @Test fun `another text, kind, reason or choice under the same id is another request`() {
        for (c in changed) assertNotEquals(command.asked, c.asked, "$c")
        // What is not asked is not part of it.
        assertEquals(command.asked, command.copy(place = "elsewhere", answered = AnswerState.Unknown).asked)
        val q = FakeRequests.named("questions") as QuestionsRequest
        assertNotEquals(q.asked, q.copy(questions = q.questions.map { it.copy(text = it.text + "?") }).asked)
        assertEquals(q.asked, q.copy(answered = AnswerState.NotSent).asked)
    }

    @Test fun `an answer to what the request said before goes nowhere`() {
        for (c in changed) {
            val rig = rig(command)
            rig.now(c)
            rig.requests.decide(command, Decision.Accept)
            rig.requests.decide(command, Decision.Decline)
            assertTrue(rig.answers.isEmpty(), "$c")
        }
        val rig = rig(command)
        rig.now(command.copy(place = "elsewhere"))
        rig.requests.decide(command, Decision.Accept)
        assertEquals(command, rig.answers.single().seen, "what was seen travels with it")
    }

    @Test fun `choices of a question that says something else by now are dropped`() {
        val q = FakeRequests.named("questions") as QuestionsRequest
        val rig = rig(q)
        rig.requests.pick(q, q.questions[0], q.questions[0].choices[1])
        assertEquals(1, rig.requests.form(q).drafts.size)
        val other = q.copy(questions = q.questions.map { it.copy(text = "Delete everything?") })
        rig.now(other)
        assertTrue(rig.requests.form(other).drafts.isEmpty())
        rig.requests.pick(q, q.questions[1], q.questions[1].choices[0])
        rig.requests.submit(q)
        assertTrue(rig.answers.isEmpty())
    }

    @Test fun `the guard is another one for another text, and starts again when it can be answered again`() {
        var key by mutableStateOf<Any>(command.asked)
        var step by mutableStateOf<Any>("")
        lateinit var guard: Guard
        Headless { guard = rememberGuard(key, step) }.use { ui ->
            val first = guard
            key = command.copy(place = "elsewhere").asked
            ui.frames(2)
            assertSame(first, guard)
            key = command.copy(text = "rm -rf /").asked
            ui.frames(2)
            assertNotSame(first, guard)
            val second = guard
            val round = second.round
            step = "Waiting for Studio"
            ui.frames(2)
            assertSame(second, guard)
            assertEquals(round + 1, second.round)
            assertFalse(second.open)
        }
    }

    @Test fun `the sheet closes when the request says something else, is over or is answered`() {
        for (next in listOf(command.copy(text = "rm -rf /"), command.copy(offer = options.offer), null, command.copy(answered = AnswerState.Sending))) {
            val rig = rig(command)
            var closed = 0
            Headless { CloseWhenOver(rig.requests, command) { closed++ } }.use { ui ->
                ui.frames(3)
                assertEquals(0, closed)
                rig.now(command.copy(place = "elsewhere"))
                ui.frames(3)
                assertEquals(0, closed, "the same one")
                rig.now(next)
                ui.frames(3)
                assertEquals(1, closed, "$next")
            }
        }
    }

    // Nothing to read

    @Test fun `a request without words is not allowed, anywhere`() {
        for (text in listOf("", " ", "\n\t ")) for (kind in listOf(ApprovalKind.Command, ApprovalKind.Other, ApprovalKind.Permission, ApprovalKind.FileRead, ApprovalKind.FileChange)) {
            val r = ApprovalRequest("r", kind, text)
            assertTrue(hasNoWords(r))
            val ways = reviewWays(r)
            assertFalse(ways.allow, "$kind")
            assertTrue(ways.instead!!.startsWith("It came without words."), "it says so")
            assertEquals(kind == ApprovalKind.FileChange, ways.changes, "and leads to the changes, or to the machine")
            val rig = rig(r)
            for (d in listOf(Decision.Accept, Decision.AcceptForSession, Decision.AcceptAlways)) rig.requests.decide(r, d)
            assertTrue(rig.answers.isEmpty())
            rig.requests.decide(r, Decision.Decline)
            assertEquals(1, rig.answers.size, "denying needs no words")
        }
        assertEquals("Change files?", approvalTitle(ApprovalRequest("r", ApprovalKind.FileChange, "")))
        assertTrue(reviewWays(command).let { it.allow && it.instead == null })
        assertFalse(reviewWays(command.copy(text = "x".repeat(100_001))).allow)
        assertFalse(hasNoWords(FakeRequests.named("files") as ApprovalRequest))
    }

    // Only online and live

    @Test fun `nothing is answered while the machine is away or the thread is behind, and the card says why`() {
        val q = FakeRequests.named("later") as QuestionsRequest
        for ((phase, words) in listOf(ReachPhase.Away to "Waiting for Studio", ReachPhase.Behind to "Catching up with Studio")) {
            val reach = ThreadReach(phase, "Studio")
            assertEquals(words, answerNotice(command, reach))
            val rig = rig(command, reach)
            rig.requests.decide(command, Decision.Accept)
            rig.requests.decide(command, Decision.Decline)
            assertTrue(rig.answers.isEmpty())
            val asks = rig(q, reach)
            asks.requests.pick(q, q.questions[0], q.questions[0].choices[0])
            asks.requests.submit(q)
            asks.requests.dismiss(q)
            assertNull(asks.composer.answering)
            assertTrue(asks.answers.isEmpty())
        }
        assertNull(answerNotice(command, ThreadReach(ReachPhase.Live, "Studio")))
        assertEquals("Your answer waits for Studio", answerNotice(command.copy(answered = AnswerState.Waiting), ThreadReach(ReachPhase.Away, "Studio")))
        assertEquals("Your answer is not confirmed yet", answerNotice(command.copy(answered = AnswerState.Unknown), ThreadReach(ReachPhase.Away, "Studio")))
        assertEquals("Waiting for the machine", ThreadReach(ReachPhase.Away).notice)
    }

    @Test fun `why full access asks is T3's word, also for what this version does not know`() {
        assertNull(AccessOverride.of(null))
        assertEquals(AccessOverride.AskRule, AccessOverride.of("ask_rule"))
        assertEquals(AccessOverride.ProviderCheck, AccessOverride.of("provider_check"))
        assertEquals(AccessOverride.Other, AccessOverride.of("something new"))
        assertTrue(AccessOverride.AskRule.words.startsWith("Full access skips approvals, but an ask rule in the agent's own settings"))
        assertTrue(AccessOverride.ProviderCheck.words.endsWith("approve it if it's what you expect."))
    }

    @Test fun `a reason that cannot be sent now stays in the field and goes later`() {
        for (reach in listOf(ThreadReach(ReachPhase.Away, "Studio"), ThreadReach(ReachPhase.Behind, "Studio"))) {
            val rig = rig(command)
            rig.type("my draft")
            rig.requests.sayWhy(command)
            rig.type("use the other port")
            rig.source.change { it.copy(thread = it.thread.copy(reach = reach)) }
            rig.composer.store.send(ComposerAction.FreshSession)
            rig.composer.send()
            assertTrue(rig.answers.isEmpty())
            assertEquals("use the other port", rig.composer.text.text.toString())
            assertNotNull(rig.composer.answering)
            rig.source.change { it.copy(thread = it.thread.copy(reach = ThreadReach())) }
            rig.composer.store.send(ComposerAction.FreshSession)
            rig.composer.send()
            assertEquals(RequestAnswer.Decided(Decision.Decline, "use the other port"), rig.answers.single().answer)
            assertEquals("my draft", rig.composer.text.text.toString())
        }
    }

    @Test fun `a reason that did not get through is there again`() {
        val rig = rig(command)
        rig.requests.sayWhy(command)
        rig.type("use the other port")
        rig.composer.send()
        rig.source.answered(command.id, AnswerState.NotSent)
        rig.composer.store.send(ComposerAction.FreshSession)
        rig.requests.sayWhy(rig.requests.shown as ApprovalRequest)
        assertEquals("use the other port", rig.composer.text.text.toString())
        // Also when the request says something else by now: nothing was sent to it, and the words are the user's.
        rig.type("use port 8080")
        rig.now(command.copy(text = "another command"))
        rig.requests.changed()
        assertNull(rig.composer.answering)
        rig.requests.sayWhy(rig.requests.shown as ApprovalRequest)
        assertEquals("use port 8080", rig.composer.text.text.toString())
    }

    @Test fun `an answer of one's own that cannot be sent now stays in the field`() {
        val one = FakeRequests.named("one") as QuestionsRequest
        val rig = rig(one)
        rig.source.change { it.copy(thread = it.thread.copy(reach = ThreadReach(ReachPhase.Away, "Studio"))) }
        rig.composer.store.send(ComposerAction.FreshSession)
        rig.requests.write(one, one.questions[0], "neither")
        assertFalse(rig.requests.submit(one))
        assertTrue(rig.answers.isEmpty())
        rig.source.change { it.copy(thread = it.thread.copy(reach = ThreadReach(ReachPhase.Live, "Studio"))) }
        rig.composer.store.send(ComposerAction.FreshSession)
        assertTrue(rig.requests.submit(one))
        assertEquals(RequestAnswer.Answers(mapOf("old" to QuestionAnswer.One("neither"))), rig.answers.single().answer)
    }

    @Test fun `the provider's warning is there whatever became of an answer`() {
        val r = command.copy(offer = ApprovalOffer(listOf(ApprovalOption(Decision.Accept, "Allow", "Deletes files"))))
        assertEquals(listOf("Deletes files"), warnings(r))
        assertEquals(listOf("Your answer was not sent", "Deletes files"), warnings(r.copy(answered = AnswerState.NotSent)))
        assertEquals(listOf("Your answer was not delivered", "Holds characters that do not show", "Deletes files"), warnings(r.copy(answered = AnswerState.NotDelivered, text = "ls ​")))
    }

    // Words that come back

    private fun Rig.give(id: String, draft: Draft) {
        source.change { it.copy(thread = it.thread.copy(given = GivenBack(id, draft))) }
        composer.store.send(ComposerAction.FreshSession)
        composer.takeGiven()
    }

    @Test fun `words that come back never take the place of what is being typed`() {
        val rig = Rig()
        rig.give("m1", Draft("from before"))
        assertEquals("from before", rig.composer.text.text.toString())
        rig.type("half a thought")
        rig.give("m2", Draft("taken back @x", listOf(Mention("@x", "[x](y)"))))
        assertEquals("taken back @x\n\nhalf a thought", rig.composer.text.text.toString())
        assertEquals(listOf("m1", "m2"), rig.heard<ComposerAction.Took>().map { it.id })
        val heard = rig.source.heard
        assertTrue(heard.indexOfFirst { it is ComposerAction.SaveDraft } < heard.indexOfFirst { it is ComposerAction.Took }, "the draft is saved first")
        assertEquals(Draft("taken back @x\n\nhalf a thought", listOf(Mention("@x", "[x](y)"))), rig.heard<ComposerAction.SaveDraft>().last().draft)
        // Given once more, because nobody had heard that they were taken: not a second time into the field.
        rig.give("m2", Draft("taken back @x"))
        assertEquals("taken back @x\n\nhalf a thought", rig.composer.text.text.toString())
    }

    @Test fun `nor of an answer that is being written`() {
        val rig = rig(command)
        rig.type("my draft")
        rig.requests.sayWhy(command)
        rig.type("my answer")
        rig.give("m1", Draft("taken back"))
        assertEquals("my answer", rig.composer.text.text.toString())
        assertEquals("taken back\n\nmy draft", rig.heard<ComposerAction.SaveDraft>().last().draft.text, "kept at once")
        rig.composer.leaveAnswer()
        assertEquals("taken back\n\nmy draft", rig.composer.text.text.toString())
    }

    @Test fun `one name for two things is written out`() {
        val a = Draft("see @x", listOf(Mention("@x", "[x](one)")))
        val b = Draft("and @x", listOf(Mention("@x", "[x](two)")))
        assertEquals(Draft("see [x](one)\n\nand @x", listOf(Mention("@x", "[x](two)"))), a.before(b))
        assertEquals(b, Draft(" ").before(b))
        assertEquals(a, a.before(Draft("\n")))
    }
}
