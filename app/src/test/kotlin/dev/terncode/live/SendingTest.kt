package dev.terncode.live

import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.ReachPhase
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.stands
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** From a tap to the outbox and back, over a machine that the test plays. */
class SendingTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    private fun rig(outbox: PlayedOutbox = PlayedOutbox()) = Rig(directory.toFile(), outbox).also { rigs += it }

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private val key = ThreadKey("env", "t")

    private fun message(id: String, text: String = "hello", mode: SendMode = SendMode.Start) = OutgoingMessage(id, Draft(text), mode = mode)

    private fun json(p: String): JsonObject = ServerCatalog.parse(p)

    private fun JsonObject.s(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun states(c: LiveComposer) = c.state.value.outgoing.map { it.id to it.state }

    @Test
    fun `the bubble is in the state when the tap returns, also before there is a machine`() {
        val rig = rig()
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain {
            composer.dispatch(ComposerAction.Send(message("m1")))
            assertEquals(listOf("m1" to SendState.Sending), states(composer))
        }
        rig.bring()
        rig.until("sent") { rig.played.sent.isNotEmpty() }
        val command = rig.played.sent.single().command
        assertEquals("m1", command.messageId, "the message has the id that its bubble has")
        assertEquals("m1", json(command.payload).s("messageId"))
        assertEquals("hello", json(command.payload).s("text"))
        assertEquals(listOf("m1" to SendState.Sending), states(composer), "one bubble, not two")
        rig.onSync { rig.played.sent.single().reply(OutboxReply.Accepted(9)) }
        rig.until("acknowledged") { states(composer) == listOf("m1" to SendState.Sent) }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 9, listOf("m1")), PlayedMachine.SYNCED)
        rig.until("seen in the thread") { composer.state.value.outgoing.isEmpty() }
        assertEquals(1, rig.played.sent.size)
    }

    @Test
    fun `a message that cannot be stored was not sent, keeps its words and its id`() {
        val outbox = PlayedOutbox()
        val rig = rig(outbox).bring()
        rig.until("ready") { rig.machine.isOnline }
        rig.backend.drafts.save("env/t", Draft("hello"))
        rig.backend.drafts.flush()
        outbox.isFull = true
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain {
            composer.dispatch(ComposerAction.SaveDraft(Draft()))
            composer.dispatch(ComposerAction.Send(message("m1")))
        }
        rig.until("said") { states(composer) == listOf("m1" to SendState.NotSent) }
        Thread.sleep(1_200)
        rig.backend.drafts.flush()
        assertEquals("hello", rig.backend.words["m1"]?.draft?.text, "on the disk, on its own way")
        outbox.isFull = false
        rig.onMain { composer.dispatch(ComposerAction.Retry("m1")) }
        rig.until("sent") { rig.played.sent.size == 1 }
        assertEquals("m1", rig.played.sent.single().command.messageId)
        rig.until("gone from the disk") {
            rig.backend.drafts.flush()
            rig.backend.words["m1"] == null && Drafts(java.io.File(directory.toFile(), "drafts")).also { it.load() }["env/t"].text.isEmpty()
        }
    }

    @Test
    fun `while a message may have arrived it can be neither edited nor sent anew`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.played.lose(comesBack = false)
        rig.until("unknown") { states(composer) == listOf("m1" to SendState.Unknown) }
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("said") { rig.notices.isNotEmpty() }
        rig.settle()
        assertNull(composer.state.value.thread.given, "no words for a second message")
        assertEquals(listOf("m1" to SendState.Unknown), states(composer))
        rig.onMain { composer.dispatch(ComposerAction.Discard("m1")) }
        rig.settle()
        assertEquals(listOf("m1" to SendState.Unknown), states(composer), "offline is not `no look-up possible`")

        // The machine is there again and has it.
        rig.played.isThere = true
        rig.onMain { composer.dispatch(ComposerAction.Retry("m1")) }
        rig.until("looked up") { "t" in rig.played.threads }
        assertEquals(1, rig.played.sent.size, "looked up first, not sent again")
        rig.played.thread("t", PlayedMachine.window("t", 9, listOf("m1")), PlayedMachine.SYNCED)
        rig.until("found") { composer.state.value.outgoing.isEmpty() }
        assertEquals(1, rig.played.sent.size)
    }

    @Test
    fun `what the machine was asked about and does not have goes again as it is`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.played.lose(comesBack = true)
        rig.until("again there") { rig.machine.isOnline && rig.played.subscribed.count { it == "t" } == 2 && "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 9), PlayedMachine.SYNCED)
        rig.until("sent again") { rig.played.sent.size == 2 }
        assertEquals(rig.played.sent[0].command, rig.played.sent[1].command, "the identical command")
    }

    @Test
    fun `a refusal says why and gives the words back`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1", "my words"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent.single().reply(OutboxReply.Refused("no such model")) }
        rig.until("refused") { states(composer) == listOf("m1" to SendState.Refused) }
        assertEquals("no such model", composer.state.value.outgoing.single().note)
        assertEquals(false, composer.state.value.outgoing.single().canEdit, "the thread was not looked up yet")
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.settle()
        assertNull(composer.state.value.thread.given)
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 9), PlayedMachine.SYNCED)
        rig.until("looked up") { composer.state.value.outgoing.single().canEdit }
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("taken") { composer.state.value.thread.given != null }
        assertEquals("my words", composer.state.value.thread.given!!.draft.text)
        rig.until("gone") { composer.state.value.outgoing.isEmpty() && rig.onSync { rig.machine.commands("t") }.isEmpty() }
    }

    @Test
    fun `where nobody can be asked the user may drop it, and it says that it may have arrived`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.played.lose(comesBack = true)
        rig.until("looked at again") { rig.machine.isOnline && rig.played.subscribed.count { it == "t" } == 2 && "t" in rig.played.threads }
        rig.played.refuseThread("t")
        rig.until("unfindable", 30_000) { states(composer) == listOf("m1" to SendState.Unfindable) }
        rig.until("dropped", 30_000) {
            rig.onMain { composer.dispatch(ComposerAction.Discard("m1")) }
            rig.settle()
            composer.state.value.outgoing.isEmpty()
        }
        assertEquals(1, rig.played.sent.size)
    }

    @Test
    fun `after the process has died the messages come from the outbox and the draft from its file`() {
        val outbox = PlayedOutbox()
        val first = rig(outbox).bring()
        first.until("ready") { first.machine.isOnline }
        val composer = first.onMain { LiveComposer(first.backend, key) }
        first.onMain {
            composer.dispatch(ComposerAction.Send(message("m1", "on its way")))
            composer.dispatch(ComposerAction.SaveDraft(Draft("half a thought")))
        }
        first.until("sent") { first.played.sent.size == 1 }
        first.backend.drafts.flush()
        first.close()
        rigs.clear()
        val second = rig(outbox)
        second.backend.load()
        val again = second.onMain { LiveComposer(second.backend, key) }
        assertEquals("half a thought", again.state.value.thread.draft.text)
        second.bring(start = false)
        second.played.isThere = false
        second.backend.start()
        second.until("from the outbox") { states(again) == listOf("m1" to SendState.Unknown) }
        assertEquals("on its way", again.state.value.outgoing.single().draft.text)
        assertTrue(second.played.sent.isEmpty())
    }

    @Test
    fun `a new thread is made first, then gets its message, and is open before the machine knows it`() {
        val rig = rig().live(PlayedMachine.row("other"))
        rig.played.httpThread = { ThreadLoad.Missing }
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("the models") { source.composer.state.value.run.model.model == "tern-fast" }
        assertEquals("p", source.state.value.project?.projectId)
        assertEquals(Access.Edits, source.composer.state.value.run.access, "the machine's default")
        rig.onMain {
            source.dispatch(NewThreadAction.SetWorktree(true))
            assertEquals(false, source.state.value.worktree)
            source.composer.dispatch(ComposerAction.SetRun(source.composer.state.value.run.copy(model = ModelSelection("ternFake", "tern-deep")), emptyList()))
        }
        val (ref, composer) = rig.onMain {
            val ref = source.launch(message("m1", "Build it\nplease"))
            ref to LiveComposer(rig.backend, ThreadKey(ref.environmentId, ref.threadId))
        }
        assertEquals(listOf("m1" to SendState.Sending), states(composer))
        rig.until("created") { rig.played.sent.size == 1 }
        val create = json(rig.played.sent[0].command.payload)
        assertEquals(listOf("thread.create", ref.threadId, "p", "Build it", "auto-accept-edits", "default"), listOf("type", "threadId", "projectId", "title", "runtimeMode", "interactionMode").map { create.s(it) })
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(4)) }
        rig.until("message") { rig.played.sent.size == 2 }
        val sent = json(rig.played.sent[1].command.payload)
        assertEquals(listOf("message.dispatch", "m1", "Build it\nplease"), listOf("type", "messageId", "text").map { sent.s(it) })
        assertEquals(listOf("m1"), composer.state.value.outgoing.map { it.id })
    }

    // Requests

    private fun approval(rig: Rig): LiveComposer {
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.window("t", 5, request = "q1"), PlayedMachine.SYNCED)
        rig.until("asked") { composer.state.value.request?.id == "q1" }
        return composer
    }

    @Test
    fun `a request is answered once, under its own id`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = approval(rig)
        assertEquals("ls", (composer.state.value.request as ApprovalRequest).text)
        assertEquals("plan", composer.state.value.thread.interactionMode, "the thread's own")
        val seen = checkNotNull(composer.state.value.request)
        rig.onMain {
            composer.dispatch(ComposerAction.Answer(seen, RequestAnswer.Decided(Decision.Accept)))
            assertEquals(AnswerState.Sending, composer.state.value.request?.answered, "in the state when the tap returns")
            composer.dispatch(ComposerAction.Answer(seen, RequestAnswer.Decided(Decision.Decline)))
        }
        rig.until("sent") { rig.played.sent.isNotEmpty() }
        rig.settle()
        assertEquals(1, rig.played.sent.size, "no second answer while the first is on its way")
        assertEquals("accept", json(rig.played.sent.single().command.payload).s("decision"))
        assertEquals(AnswerState.Sending, composer.state.value.request?.answered, "the card is gone")
        rig.played.lose(comesBack = false)
        rig.until("unknown") { composer.state.value.request?.answered == AnswerState.Unknown }
        rig.onMain { composer.dispatch(ComposerAction.Answer(checkNotNull(composer.state.value.request), RequestAnswer.Decided(Decision.Decline))) }
        rig.settle()
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size, "nothing that may have arrived is given again")
    }

    @Test
    fun `an answer the machine refused can be given again, and leaves nothing behind`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = approval(rig)
        rig.onMain { composer.dispatch(ComposerAction.Answer(checkNotNull(composer.state.value.request), RequestAnswer.Decided(Decision.Accept))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Refused("busy")) }
        rig.until("told") { rig.notices.any { "busy" in it } }
        // The thread is looked up after the refusal before anything else is offered.
        rig.until("looked up again") { rig.played.subscribed.count { it == "t" } == 2 && "t" in rig.played.threads }
        assertTrue(composer.state.value.request.let { it == null || it.answered.stands })
        rig.played.thread("t", PlayedMachine.SYNCED)
        rig.until("open again") { composer.state.value.request?.answered == AnswerState.Open && composer.state.value.thread.reach.phase == ReachPhase.Live }
        rig.until("dropped") { rig.onSync { rig.machine.commands("t") }.isEmpty() }
        rig.onMain { composer.dispatch(ComposerAction.Answer(checkNotNull(composer.state.value.request), RequestAnswer.Decided(Decision.Decline))) }
        rig.until("sent") { rig.played.sent.size == 2 }
        assertEquals("decline", json(rig.played.sent[1].command.payload).s("decision"))
    }

    @Test
    fun `access is shown at once and taken back when the machine refuses it`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = approval(rig)
        assertEquals(Access.Ask, composer.state.value.run.access)
        rig.onMain {
            composer.dispatch(ComposerAction.SetRun(composer.state.value.run.copy(access = Access.Full), emptyList()))
            assertEquals(Access.Full, composer.state.value.run.access)
        }
        rig.until("sent") { rig.played.sent.size == 1 }
        assertEquals("thread.runtime-mode.set" to "full-access", json(rig.played.sent.single().command.payload).let { it.s("type") to it.s("runtimeMode") })
        rig.onSync { rig.played.sent.single().reply(OutboxReply.Refused("not here")) }
        rig.until("taken back") { composer.state.value.run.access == Access.Ask }
    }

    @Test
    fun `a chosen model goes with the next message and not before`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = approval(rig)
        rig.onMain { composer.dispatch(ComposerAction.SetRun(composer.state.value.run.copy(model = ModelSelection("ternFake", "tern-deep")), listOf(ModelSelection("ternFake", "tern-fast")))) }
        rig.settle()
        assertTrue(rig.played.sent.isEmpty())
        assertEquals("tern-fast", composer.state.value.models.recents.single().model)
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        assertEquals("tern-deep", (json(rig.played.sent.single().command.payload)["modelSelection"] as JsonObject).s("model"))
        assertEquals(OutboxStatus.InFlight, rig.onSync { rig.machine.commands("t") }.single().status)
    }

    @Test
    fun `what cannot be proven is sent again by a tap, as the identical command`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key, patience = 300) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.played.lose(comesBack = false)
        rig.until("unknown") { states(composer) == listOf("m1" to SendState.Unknown) }
        // Overtaken: from now on it never goes by itself.
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m2", "second"))) }
        rig.settle()
        rig.played.isThere = true
        rig.onMain { composer.dispatch(ComposerAction.Retry("m1")) }
        rig.until("looked at") { rig.machine.isOnline && rig.played.subscribed.count { it == "t" } == 2 && "t" in rig.played.threads }
        // The newest rows only: that m1 is not among them proves nothing.
        rig.played.thread("t", PlayedMachine.window("t", 9, hasMore = true), PlayedMachine.SYNCED)
        rig.until("offered") { states(composer).first() == "m1" to SendState.Unproven }
        assertEquals(1, rig.played.sent.count { it.command.messageId == "m1" })
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.settle()
        assertNull(composer.state.value.thread.given, "still no second message")
        rig.until("the next one has passed it") { rig.played.sent.last().command.messageId == "m2" }
        rig.onSync { rig.played.sent.last().reply(OutboxReply.Accepted(10)) }
        rig.onMain { composer.dispatch(ComposerAction.Retry("m1")) }
        rig.until("sent again") { rig.played.sent.count { it.command.messageId == "m1" } == 2 }
        val both = rig.played.sent.filter { it.command.messageId == "m1" }.map { it.command }
        assertEquals(both[0], both[1])
    }

    @Test
    fun `a message that is too long is not sent and says the number`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1", "x".repeat(210_000)))) }
        rig.until("said") { rig.notices.any { "200000" in it } && states(composer) == listOf("m1" to SendState.NotSent) }
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("the words are back") { composer.state.value.thread.given?.draft?.text?.length == 210_000 }
    }

    /** The app starts without a line and the user writes at once. */
    @Test
    fun `without the machine a message says that it waits, whenever the machine was last there`() {
        for (wasThere in listOf(false, true)) {
            val rig = rig()
            rig.bring(start = false, isThere = wasThere)
            rig.backend.start()
            if (wasThere) {
                rig.until("ready") { rig.machine.isOnline }
                rig.played.lose(comesBack = false)
                rig.until("away") { !rig.machine.isOnline }
            }
            val composer = rig.onMain { LiveComposer(rig.backend, ThreadKey("env", "t")) }
            rig.settle()
            rig.onMain { composer.dispatch(ComposerAction.Send(OutgoingMessage("m1", Draft("offline")))) }
            rig.until("waits: ${composer.state.value.outgoing}") { composer.state.value.outgoing.singleOrNull()?.state == SendState.Waiting }
            rig.close()
        }
    }
}
