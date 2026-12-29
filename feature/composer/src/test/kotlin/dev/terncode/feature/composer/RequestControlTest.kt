package dev.terncode.feature.composer

import androidx.compose.runtime.BroadcastFrameClock
import dev.terncode.feature.composer.fake.FakeNewThread
import dev.terncode.feature.composer.fake.FakeRequests
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.QuestionAnswer
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.ThreadSide
import dev.terncode.feature.composer.model.answerable
import dev.terncode.feature.composer.model.canDismiss
import dev.terncode.feature.composer.newthread.MachineChoice
import dev.terncode.feature.composer.newthread.MachineIcon
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.NewThreadState
import dev.terncode.feature.composer.newthread.ProjectChoice
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.newthread.RepoChoice
import dev.terncode.feature.composer.newthread.Repositories
import dev.terncode.feature.composer.newthread.canLaunch
import dev.terncode.feature.composer.newthread.findProjects
import dev.terncode.feature.composer.newthread.projectOn
import dev.terncode.feature.composer.request.Guard
import dev.terncode.feature.composer.request.reviewLines
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RequestControlTest {
    private fun rig(name: String) = Rig { it.copy(thread = ThreadSide(request = FakeRequests.named(name))) }
    private val Rig.approval get() = requests.shown as ApprovalRequest
    private val Rig.questions get() = requests.shown as QuestionsRequest
    private val Rig.answers get() = heard<ComposerAction.Answer>()

    @Test fun `an answer goes out once, under the id that was seen, and the card is gone`() {
        val rig = rig("command")
        val r = rig.approval
        rig.requests.decide(r, Decision.Accept)
        assertNull(rig.requests.shown)
        rig.requests.decide(r, Decision.Accept)
        rig.requests.decide(r, Decision.Decline)
        assertEquals(listOf(ComposerAction.Answer(r, RequestAnswer.Decided(Decision.Accept))), rig.answers)
    }

    @Test fun `an answer to an older request goes nowhere`() {
        val rig = rig("command")
        val old = rig.approval
        rig.source.change { it.copy(thread = it.thread.copy(request = FakeRequests.named("long"))) }
        rig.composer.store.send(ComposerAction.FreshSession)
        rig.requests.decide(old, Decision.Accept)
        assertTrue(rig.answers.isEmpty())
        assertEquals("long", rig.requests.shown?.id)
    }

    @Test fun `the card comes back with the outbox's word and not with the time`() {
        val rig = Rig { it.copy(thread = ThreadSide(request = FakeRequests.named("command"))) }
        val r = rig.approval
        rig.requests.decide(r, Decision.Accept)
        assertNull(rig.requests.shown, "gone with the tap")
        rig.source.answered("command", AnswerState.NotSent)
        rig.composer.store.send(ComposerAction.FreshSession)
        assertEquals(AnswerState.NotSent, rig.requests.shown?.answered)
        rig.requests.decide(r, Decision.Decline)
        assertEquals(2, rig.answers.size)
        for (s in listOf(AnswerState.Waiting, AnswerState.Unknown)) {
            rig.source.change { it.copy(thread = it.thread.copy(request = (FakeRequests.named("command") as ApprovalRequest).copy(answered = s))) }
            rig.composer.store.send(ComposerAction.FreshSession)
            assertEquals(s, rig.requests.shown?.answered)
            rig.requests.decide(r, Decision.Accept)
            assertEquals(2, rig.answers.size, "no second one while the first stands: $s")
        }
    }

    @Test fun `deny and say why`() {
        val rig = rig("command")
        val r = rig.approval
        rig.type("my draft")
        rig.composer.answer("Deny and say why", "") { rig.requests.decide(r, Decision.Decline, it) }
        assertEquals("", rig.composer.text.text.toString())
        rig.type("use the other port")
        rig.composer.send()
        assertEquals(RequestAnswer.Decided(Decision.Decline, "use the other port"), rig.answers.single().answer)
        assertEquals("my draft", rig.composer.text.text.toString())
        assertTrue(rig.host.sent.isEmpty())
    }

    @Test fun `a message sent while an approval waits answers it`() {
        val rig = rig("command")
        val r = rig.approval
        rig.type("try the other port")
        rig.composer.send()
        val redirect = rig.heard<ComposerAction.Redirect>().single()
        assertEquals(r.id, redirect.seen.id)
        assertEquals("try the other port", redirect.message.text)
        val feedback = Rig { it.copy(thread = ThreadSide(request = r.copy(offer = r.offer.copy(feedback = true)))) }
        feedback.type("use the other port")
        feedback.composer.send()
        assertEquals(RequestAnswer.Decided(Decision.Decline, "use the other port"), feedback.answers.single().answer)
        assertTrue(feedback.heard<ComposerAction.Send>().isEmpty() && feedback.heard<ComposerAction.Redirect>().isEmpty())
    }

    @Test fun `the composer's draft is never touched by an answer`() {
        val rig = rig("one")
        val r = rig.questions
        rig.type("my draft")
        rig.requests.write(r, r.questions[0], "typed here")
        rig.requests.submit(r)
        assertEquals("my draft", rig.composer.text.text.toString())
        assertNull(rig.composer.answering)
        assertEquals(RequestAnswer.Answers(mapOf("old" to QuestionAnswer.One("typed here"))), rig.answers.single().answer)
        assertTrue(rig.host.sent.isEmpty())
    }

    @Test fun `a tap only marks, Submit sends`() {
        val rig = rig("one")
        val r = rig.questions
        rig.requests.pick(r, r.questions[0], r.questions[0].choices[1])
        assertTrue(rig.answers.isEmpty())
        rig.requests.submit(r)
        assertEquals(RequestAnswer.Answers(mapOf("old" to QuestionAnswer.One("Remove it now"))), rig.answers.single().answer)
    }

    @Test fun `three questions at once`() {
        val rig = rig("questions")
        val r = rig.questions
        val (old, wait, which) = r.questions
        rig.requests.pick(r, which, which.choices[0])
        rig.requests.pick(r, old, old.choices[0])
        assertFalse(rig.requests.submit(r), "one is still open")
        rig.requests.write(r, wait, "5 minutes")
        rig.requests.pick(r, which, which.choices[2])
        assertTrue(rig.requests.submit(r))
        assertEquals(
            mapOf(
                "old" to QuestionAnswer.One("Keep it for one release"), "wait" to QuestionAnswer.One("5 minutes"),
                "which" to QuestionAnswer.Many(listOf("Timeouts", "429 with Retry-After")),
            ),
            (rig.answers.single().answer as RequestAnswer.Answers).byQuestion,
        )
    }

    @Test fun `nothing chosen out of many is an answer`() {
        val rig = rig("later")
        rig.requests.submit(rig.questions)
        assertEquals(RequestAnswer.Answers(mapOf("which" to QuestionAnswer.Many(emptyList()))), rig.answers.single().answer)
    }

    @Test fun `a question that allows it is dismissed, once, under its id`() {
        val rig = rig("later")
        val r = rig.questions
        rig.type("my draft")
        rig.requests.dismiss(r)
        assertNull(rig.requests.shown)
        assertEquals("my draft", rig.composer.text.text.toString())
        rig.requests.dismiss(r)
        rig.requests.submit(r)
        assertEquals(listOf(ComposerAction.Answer(r, RequestAnswer.Dismissed)), rig.answers)
    }

    @Test fun `folded and opened again, with what was chosen`() {
        val rig = rig("questions")
        val r = rig.questions
        rig.requests.pick(r, r.questions[0], r.questions[0].choices[1])
        rig.requests.fold(r, true)
        assertTrue(rig.requests.isFolded(r))
        rig.requests.fold(r, false)
        assertEquals(listOf("Remove it now"), rig.requests.form(r).draft(r.questions[0]).selected)
    }

    @Test fun `a question the agent waits for has no dismissal, as in T3`() {
        for (name in listOf("questions", "one", "text")) {
            val rig = rig(name)
            assertFalse(canDismiss(rig.questions))
            rig.requests.dismiss(rig.questions)
            assertTrue(rig.answers.isEmpty())
            assertEquals(name, rig.requests.shown?.id)
        }
        assertFalse(canDismiss(FakeRequests.named("command")!!))
    }

    @Test fun `a dismissal for an older question goes nowhere, and none while a word is unconfirmed`() {
        val rig = rig("later")
        val old = rig.questions
        rig.source.change { it.copy(thread = it.thread.copy(request = FakeRequests.named("left"))) }
        rig.composer.store.send(ComposerAction.FreshSession)
        rig.requests.dismiss(old)
        assertTrue(rig.answers.isEmpty())
        assertFalse(canDismiss(old.copy(answered = AnswerState.Unknown)))
        assertTrue(canDismiss(old.copy(answered = AnswerState.NotSent)))
    }

    @Test fun `when the agent is gone the question can only be dismissed`() {
        val rig = rig("left")
        val r = rig.questions
        assertFalse(answerable(r))
        rig.requests.pick(r, r.questions[0], r.questions[0].choices[0])
        rig.requests.write(r, r.questions[1], "late")
        assertFalse(rig.requests.submit(r))
        assertTrue(rig.requests.form(r).draft(r.questions[0]).selected.isEmpty())
        assertTrue(rig.answers.isEmpty())
        rig.requests.dismiss(r)
        assertEquals(RequestAnswer.Dismissed, rig.answers.single().answer)
    }

    @Test fun `choices for a request that is gone are dropped`() {
        val rig = rig("questions")
        val old = rig.questions
        rig.source.change { it.copy(thread = it.thread.copy(request = FakeRequests.named("later"))) }
        rig.composer.store.send(ComposerAction.FreshSession)
        rig.requests.pick(old, old.questions[0], old.questions[0].choices[0])
        assertTrue(rig.requests.form(old).drafts.isEmpty())
    }

    @Test fun `a sent or gone request shows nothing to press`() {
        assertEquals("unknown", rig("unknown").requests.shown?.id)
        assertNull(rig("none").requests.shown)
    }
}

class GuardTest {
    private val time = VirtualTime()
    private val frames = BroadcastFrameClock()
    private val guard = Guard(now = { time.now })

    private fun start() {
        time.scope.launch(frames) { guard.run() }
    }

    private fun taps(downAt: Long? = null): Boolean {
        var hit = false
        guard.downAt = downAt
        guard.tap { hit = true }
        return hit
    }

    @Test fun `counted from the frame that shows it`() {
        start()
        time.advance(5_000)
        assertFalse(taps()) // composed long ago, never drawn
        frames.sendFrame(1)
        assertFalse(taps())
        time.advance(249)
        assertFalse(guard.open || taps())
        time.advance(1)
        assertTrue(guard.open && taps())
    }

    @Test fun `a finger that came down too early does not count however long it stays`() {
        start()
        frames.sendFrame(1)
        val early = time.now + 100
        time.advance(3_000)
        assertFalse(taps(early))
        assertTrue(taps(time.now))
    }

    @Test fun `moving closes it at once`() {
        guard.placed(500f)
        start()
        frames.sendFrame(1)
        time.advance(300)
        assertTrue(taps())
        guard.placed(501f) // less than two pixels is no move
        assertTrue(taps())
        guard.placed(460f)
        assertFalse(guard.open || taps())
        start()
        frames.sendFrame(2)
        time.advance(250)
        assertTrue(taps())
    }
}

class NewThreadTest {
    @Test fun `the repositories sent are the user's choice in the project's order, and none above eight without one`() {
        val few = (1..3).map { RepoChoice("/w/r$it", "r$it") }
        val many = (1..9).map { RepoChoice("/w/r$it", "r$it") }
        assertNull(Repositories.select(few, null).send, "no choice: the server's default")
        assertEquals(few.map { it.path }, Repositories.select(few, null).selected)
        assertEquals(listOf("/w/r1", "/w/r3"), Repositories.select(few, listOf("/w/r3", "/w/gone", "/w/r1")).send)
        val unchosen = Repositories.select(many, null)
        assertTrue(unchosen.needsChoice)
        assertTrue(unchosen.selected.isEmpty())
        assertNull(unchosen.send)
        assertEquals("r2", Repositories.relativeInside("C:\\W","c:/w/r2"))
        assertNull(Repositories.relativeInside("/w", "/w"))
    }

    private val source = FakeNewThread(VirtualTime().scope)
    private val state get() = source.state.value

    @Test fun `projects are found by name and machine`() {
        assertEquals(6, findProjects(state, " ").size)
        assertEquals(listOf("tidepool"), findProjects(state, "TIDE").map { it.name })
        assertEquals(listOf("lumen-web", "atlas-docs"), findProjects(state, "travel").map { it.name })
        assertTrue(findProjects(state, "zzz").isEmpty())
    }

    @Test fun `a machine leads to its first project, also when it is offline`() {
        assertEquals(ProjectRef("cloud", "quarry"), projectOn(state, state.machine("cloud")!!))
        assertEquals(ProjectRef("mini", "kiln"), projectOn(state, state.machine("mini")!!))
    }

    @Test fun `another machine opens the same folder of the same repository`() {
        fun p(env: String, id: String, path: String, repository: String = "", folder: String? = null) = ProjectChoice(ProjectRef(env, id), id, "A", 0, path, null, repository, folder)
        val there = listOf(p("b", "other", "/w/web", "o/other", ""), p("b", "root", "/w/app", "o/app", ""), p("b", "web", "/w/app/web", "o/app", "web"), p("b", "plain", "/w/notes"))
        fun from(p: ProjectChoice) = projectOn(NewThreadState(there + p, project = p.ref), MachineChoice("b", "B", MachineIcon.Desktop, true, ""))?.projectId
        assertEquals("web", from(p("a", "x", "C:\\app\\Web", "o/app", "Web")))
        assertEquals("root", from(p("a", "x", "/app/docs", "o/app", "docs")))
        assertEquals("plain", from(p("a", "x", "D:\\notes", "o/notes", "")))
        assertEquals("plain", from(p("a", "x", "/home/notes")))
        assertEquals("other", from(p("a", "x", "/home/none")))
    }

    @Test fun `an offline machine's thread is queued, one the phone does not know is not started`() {
        assertTrue(canLaunch(state))
        source.dispatch(NewThreadAction.PickProject(ProjectRef("mini", "kiln")))
        assertTrue(canLaunch(state))
        source.dispatch(NewThreadAction.PickProject(ProjectRef("nowhere", "x")))
        assertFalse(canLaunch(state))
    }
}

class ReviewLinesTest {
    @Test fun `nothing is lost and no character is cut in two`() {
        val long = "x".repeat(399) + "😀" + "y".repeat(900)
        for (text in listOf("a\nb\n\nc", long, long + "\n" + long)) {
            assertEquals(text.filter { it != '\n' }, reviewLines(text).joinToString(""))
        }
        assertTrue(reviewLines(long).none { it.isEmpty() || Character.isLowSurrogate(it[0]) || it.length > 400 })
        assertEquals(listOf("a", "", "b"), reviewLines("a\n\nb"))
    }
}
