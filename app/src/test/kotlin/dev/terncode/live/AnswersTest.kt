package dev.terncode.live

import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.ReachPhase
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStatus
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** What a row and a card say about an approval is what the outbox and the connection know, at every moment. */
class AnswersTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    private fun rig(outbox: PlayedOutbox = PlayedOutbox()) = Rig(directory.toFile(), outbox).also { rigs += it }

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private val key = ThreadKey("env", "t")

    private fun decisions(rig: Rig) = rig.played.sent.map { (ServerCatalog.parse(it.command.payload)["decision"] as? JsonPrimitive)?.contentOrNull }

    private fun answer(rig: Rig): RowAnswer = rig.row("t")!!.request!!.answer

    private fun phase(rig: Rig) = answer(rig).phase

    /** A row that asks for `ls`, with its text. */
    private fun asking(outbox: PlayedOutbox = PlayedOutbox()): Rig {
        val rig = rig(outbox).live(PlayedMachine.row("t", PlayedMachine.asks("q1")))
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 5, request = "q1"), PlayedMachine.SYNCED)
        rig.until("its text") { rig.row("t")?.request?.command == "ls" }
        rig.until("left") { "t" !in rig.played.threads }
        return rig
    }

    private fun seen(rig: Rig) = rig.row("t")!!.request!!

    private fun allow(rig: Rig, tap: Long = 1, seen: RowRequest = seen(rig)) = rig.backend.inbox.dispatch(InboxAction.Allow(key, seen, tap))

    /** The thread is looked at anew, and says the same. */
    private fun confirmed(rig: Rig, prompt: String = "ls") {
        rig.until("looked at anew") { rig.played.subscribed.count { it == "t" } >= 3 && "t" in rig.played.threads }
        rig.settle()
        rig.played.thread("t", PlayedMachine.window("t", 6, request = "q1", prompt = prompt), PlayedMachine.SYNCED)
    }

    @Test
    fun `an allow from a row is on its way, then with the machine, and says nothing sooner`() {
        val rig = asking()
        allow(rig)
        rig.until("on its way") { answer(rig) == RowAnswer(AnswerPhase.Going, true, 1) }
        rig.settle()
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty(), "not before the thread was asked again")
        confirmed(rig)
        rig.until("sent") { rig.played.sent.size == 1 }
        assertEquals(listOf("accept"), decisions(rig))
        rig.settle()
        assertEquals(RowAnswer(AnswerPhase.Going, true, 1), answer(rig), "sent is not allowed")
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(9)) }
        rig.until("given") { phase(rig) == AnswerPhase.Given }
        assertEquals("Allowed", answer(rig).words("Sandbox"))
    }

    @Test
    fun `a deny while an allow is on its way says what stands`() {
        val rig = asking()
        allow(rig)
        confirmed(rig)
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.backend.inbox.dispatch(InboxAction.Deny(key, seen(rig), 2))
        rig.until("heard of") { answer(rig).tap == 2L }
        rig.settle()
        assertEquals(RowAnswer(AnswerPhase.Going, true, 2), answer(rig), "an allow stands, and no deny was stored")
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
        assertEquals("Allowing…", answer(rig).words("Sandbox"))
    }

    @Test
    fun `what could not be stored was not sent, and can be given again`() {
        val outbox = PlayedOutbox()
        val rig = asking(outbox)
        outbox.isFull = true
        allow(rig)
        confirmed(rig)
        rig.until("said") { answer(rig) == RowAnswer(AnswerPhase.NotSent, true, 1) }
        assertFalse(answer(rig).stands)
        assertTrue(rig.notices.any { "could not be saved" in it })
        outbox.isFull = false
        rig.backend.inbox.dispatch(InboxAction.Deny(key, seen(rig), 2))
        rig.until("sent") { decisions(rig) == listOf("decline") }
        // The row hears of it a moment after the machine does.
        rig.until("said on the row") { answer(rig) == RowAnswer(AnswerPhase.Going, false, 2) }
    }

    @Test
    fun `an answer whose connection died is not confirmed`() {
        val rig = asking()
        allow(rig)
        confirmed(rig)
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.played.lose(comesBack = false)
        rig.until("not confirmed") { phase(rig) == AnswerPhase.NotConfirmed }
        assertTrue(answer(rig).stands, "no second one")
        allow(rig, 2)
        rig.until("heard") { answer(rig).tap == 2L }
        rig.settle()
        assertEquals(AnswerPhase.NotConfirmed, phase(rig), "also after another tap")
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
    }

    /** T3 sends an approval first and what it asks for a moment later: the card does not show itself empty in between. */
    @Test
    fun `an approval without words is shown when it has them, or when they do not come`() {
        val rig = asking()
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 6, request = "q1", prompt = ""), PlayedMachine.SYNCED)
        rig.until("live") { composer.state.value.thread.reach.phase == ReachPhase.Live }
        rig.settle()
        assertEquals(null, composer.state.value.request)
        rig.played.thread("t", PlayedMachine.window("t", 7, request = "q1", prompt = "ls"))
        rig.until("with its words") { (composer.state.value.request as? ApprovalRequest)?.text == "ls" }
        rig.played.thread("t", PlayedMachine.window("t", 8, request = "q2", prompt = ""))
        rig.until("the other is gone") { composer.state.value.request == null }
        rig.until("it has none", 3_000) { composer.state.value.request?.id == "q2" }
    }

    @Test
    fun `an answer that is stored and cannot go waits for the machine`() {
        val rig = asking()
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 6, request = "q1"), PlayedMachine.SYNCED)
        rig.until("live") { composer.state.value.thread.reach.phase == ReachPhase.Live }
        // One command of a thread at a time: the message holds the answer up.
        rig.onMain { composer.dispatch(ComposerAction.Send(OutgoingMessage("m1", Draft("hello")))) }
        rig.until("in flight") { rig.played.sent.size == 1 }
        rig.backend.inbox.dispatch(InboxAction.Deny(key, seen(rig), 1))
        rig.until("stored") { rig.onSync { rig.machine.commands("t") }.size == 2 }
        rig.played.lose(comesBack = false)
        rig.until("waits") { answer(rig) == RowAnswer(AnswerPhase.Waiting, false, 1) }
        assertEquals("Waiting for Sandbox", answer(rig).words("Sandbox"))
        rig.until("the card too") { composer.state.value.request?.answered == AnswerState.Waiting }
        assertEquals(ReachPhase.Away to "Sandbox", composer.state.value.thread.reach.let { it.phase to it.machine })
    }

    @Test
    fun `without the machine nothing is stored, and that is said`() {
        val rig = asking()
        rig.played.lose(comesBack = false)
        rig.until("away") { rig.backend.inbox.environment("env")?.link?.live == false }
        allow(rig)
        rig.until("said") { answer(rig) == RowAnswer(AnswerPhase.NotSent, true, 1) }
        rig.backend.inbox.dispatch(InboxAction.Deny(key, seen(rig), 2))
        rig.until("said") { answer(rig) == RowAnswer(AnswerPhase.NotSent, false, 2) }
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
    }

    @Test
    fun `rows that are not all there are not live`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline && rig.played.shellSink != null }
        rig.played.shell(PlayedMachine.snapshot(PlayedMachine.row("t", PlayedMachine.asks("q1"))), PlayedMachine.SYNCED)
        rig.until("live") { rig.backend.inbox.environment("env")?.link?.live == true && rig.row("t") != null }
        rig.played.lose(comesBack = true)
        rig.until("there again") { rig.machine.isOnline && rig.played.shellSink != null }
        rig.until("behind") { rig.backend.inbox.environment("env")?.link?.let { it.online && !it.live } == true }
        rig.backend.inbox.dispatch(InboxAction.Deny(key, seen(rig), 1))
        rig.until("said") { phase(rig) == AnswerPhase.NotSent }
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty(), "an old row is not answered")
        rig.played.shell(PlayedMachine.SYNCED)
        rig.until("live again") { rig.backend.inbox.environment("env")?.link?.live == true }
    }

    @Test
    fun `other words under the same id are not allowed`() {
        val rig = asking()
        allow(rig)
        confirmed(rig, prompt = "rm -rf /")
        rig.until("said") { answer(rig) == RowAnswer(AnswerPhase.NotSent, true, 1) }
        rig.settle()
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
        // What is remembered of a thread says nothing about now: without a word of the machine nothing goes either.
        assertTrue(rig.played.sent.isEmpty())
    }

    @Test
    fun `a request that is not the one that was seen gets no answer`() {
        val rig = asking()
        val old = seen(rig)
        for ((n, other) in listOf(old.copy(id = "q0"), old.copy(command = "rm"), old.copy(command = null), old.copy(kind = RequestKind.Other)).withIndex()) {
            allow(rig, n * 2L + 1, other)
            rig.backend.inbox.dispatch(InboxAction.Deny(key, other, n * 2L + 2))
            rig.settle()
            assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty(), "$other")
            if (other.id == old.id) assertEquals(AnswerPhase.NotSent, phase(rig))
        }
        rig.played.shell("""{"kind":"thread.updated","sequence":3,"location":"active","thread":${PlayedMachine.row("t", PlayedMachine.asks("q2"))}}""")
        rig.until("another") { seen(rig).id == "q2" }
        assertEquals(AnswerPhase.Open, phase(rig), "what was said about the old one is gone")
        allow(rig, 20, old)
        rig.settle()
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
    }

    @Test
    fun `a thread that says nothing within ten seconds gets no answer`() {
        val rig = asking()
        allow(rig)
        rig.until("looked at anew") { rig.played.subscribed.count { it == "t" } >= 3 }
        rig.until("given up", 15_000) { phase(rig) == AnswerPhase.NotSent }
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
        rig.until("left again") { "t" !in rig.played.threads }
    }

    @Test
    fun `a request that full access did not let pass is never allowed from a row`() {
        for (override in listOf("ask_rule", "provider_check", "of a later server")) {
            val rig = rig().live(PlayedMachine.row("t", PlayedMachine.asks("q1")))
            rig.until("looked at") { "t" in rig.played.threads }
            rig.played.thread("t", PlayedMachine.window("t", 5, request = "q1").replace(""""requestKind":"command"""", """"requestKind":"command","fullAccessOverride":"$override""""), PlayedMachine.SYNCED)
            rig.until("read") { "t" !in rig.played.threads }
            rig.settle()
            assertNull(rig.row("t")!!.request!!.command, "Review: $override")
            rig.close()
            rigs.clear()
        }
    }

    // The card

    private fun card(rig: Rig): LiveComposer {
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 5, request = "q1"), PlayedMachine.SYNCED)
        rig.until("asked") { composer.state.value.let { it.request?.id == "q1" && it.thread.reach.phase == ReachPhase.Live } }
        return composer
    }

    private fun ready() = rig().bring().also { rig -> rig.until("ready") { rig.machine.isOnline } }

    private fun accept(rig: Rig, composer: LiveComposer, seen: ApprovalRequest = composer.state.value.request as ApprovalRequest) =
        rig.onMain { composer.dispatch(ComposerAction.Answer(seen, RequestAnswer.Decided(Decision.Accept))) }

    @Test
    fun `a card is answered with what was on it, or not at all`() {
        val rig = ready()
        val composer = card(rig)
        val seen = composer.state.value.request as ApprovalRequest
        for (other in listOf(seen.copy(text = "rm"), seen.copy(why = "no reason"), seen.copy(offer = seen.offer.copy(live = false)))) {
            accept(rig, composer, other)
            rig.until("said") { composer.state.value.request?.answered == AnswerState.NotSent }
            assertTrue(rig.notices.last() == "The request has changed", rig.notices.toString())
        }
        accept(rig, composer, seen.copy(id = "q0"))
        rig.until("said") { rig.notices.lastOrNull() == "That request is over" }
        rig.settle()
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
        // The same one with another project's name in its line is the same one.
        accept(rig, composer, seen.copy(place = "elsewhere", answered = AnswerState.NotSent))
        rig.until("sent") { rig.played.sent.size == 1 }
    }

    @Test
    fun `a card is not answered while the machine is away or the thread is behind`() {
        val rig = ready()
        val composer = card(rig)
        val seen = composer.state.value.request as ApprovalRequest
        rig.played.lose(comesBack = false)
        rig.until("away") { composer.state.value.thread.reach.phase == ReachPhase.Away }
        accept(rig, composer, seen)
        rig.until("said") { composer.state.value.request?.answered == AnswerState.NotSent }
        assertTrue(rig.notices.any { it == "Not sent: Sandbox is not there" }, rig.notices.toString())
        rig.played.isThere = true
        rig.onSync { rig.machine.retryNow() }
        rig.until("behind") { composer.state.value.thread.reach.phase == ReachPhase.Behind && "t" in rig.played.threads }
        accept(rig, composer, seen)
        rig.settle()
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty(), "nothing was stored for later")
        rig.played.thread("t", PlayedMachine.SYNCED)
        rig.until("live") { composer.state.value.thread.reach.phase == ReachPhase.Live }
        accept(rig, composer, seen)
        rig.until("sent") { rig.played.sent.size == 1 }
        assertEquals(OutboxStatus.InFlight, rig.onSync { rig.machine.commands("t") }.single().status)
    }

    @Test
    fun `an answer that cannot be stored comes back with the card`() {
        val outbox = PlayedOutbox()
        val rig = rig(outbox).bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = card(rig)
        outbox.isFull = true
        accept(rig, composer)
        rig.until("said") { composer.state.value.request?.answered == AnswerState.NotSent }
        assertTrue(rig.notices.any { "could not be saved" in it })
    }

    @Test
    fun `before there is a machine an answer is on its way, and without one it is not sent`() {
        val rig = rig()
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        val seen = ApprovalRequest("q1", dev.terncode.feature.composer.model.ApprovalKind.Command, "ls")
        accept(rig, composer, seen)
        rig.settleMain()
        rig.backend.start()
        rig.until("said") { rig.notices.any { it == "The machine is not there" } }
    }
}
