package dev.terncode.feature.composer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.rememberOverlays
import dev.terncode.feature.composer.fake.FakeCatalog
import dev.terncode.feature.composer.fake.FakeComposerSource
import dev.terncode.feature.composer.fake.FakeNet
import dev.terncode.feature.composer.fake.FakeNewThread
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.DEFAULT_INTERACTION_MODE
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.FollowUp
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.OptionValue
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.ProviderSwitch
import dev.terncode.feature.composer.model.RunActivity
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.ThreadSide
import dev.terncode.feature.composer.request.RequestControl
import dev.terncode.feature.composer.search.Suggestion
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class RecordingHost : ComposerHost {
    val sent = ArrayList<OutgoingMessage>()
    var ready = true
    override fun pick(kind: PickKind, put: (Attachment) -> Unit) = put(Attachment("a", AttachmentKind.File, "x.csv"))
    override fun canSend() = ready
    override fun sent(message: OutgoingMessage, words: Offset?) {
        sent += message
    }
    override fun openChanges(request: ApprovalRequest) = Unit
    override fun copy(text: String) = Unit
}

internal fun overlays(): Overlays {
    lateinit var o: Overlays
    Headless { o = rememberOverlays() }.close()
    return o
}

internal class Rig(net: FakeNet = FakeNet.Good, change: (ComposerState) -> ComposerState = { it }) {
    val time = VirtualTime()
    val source = FakeComposerSource(
        change(ComposerState("t", run = FakeCatalog.defaults, models = FakeCatalog.models(), suggest = FakeComposerSource.suggest)), time.scope, net,
    )
    val host = RecordingHost()
    private var ids = 0
    val composer = ComposerControl(source, overlays(), host) { "id${ids++}" }
    val requests = RequestControl(composer)

    fun type(text: String) = composer.text.set(text)
    inline fun <reified T> heard() = source.heard.filterIsInstance<T>()
}

class QueuedEditTest {
    @Test fun `a message that starts while it is edited ends the edit, and only a changed one goes the way of Save`() {
        val rig = Rig()
        val saved = ArrayList<String>()
        rig.type("my draft")
        for (words in listOf("as queued", "as queued, and more")) {
            rig.composer.editQueued("as queued", id = "m") { text, _ -> saved += text }
            rig.type(words)
            assertEquals("m", rig.composer.edited)
            rig.composer.editedLeft()
            assertEquals(null, rig.composer.edited)
            assertEquals("my draft", rig.composer.text.text.toString())
        }
        assertEquals(listOf("as queued, and more"), saved)
    }
}

class SendTest {
    @Test fun `the bubble is there and the field empty when send returns`() {
        val rig = Rig()
        rig.type("  Hello  ")
        rig.composer.send()
        assertEquals("", rig.composer.text.text.toString())
        assertEquals(listOf("id0" to SendState.Sending), rig.composer.state.outgoing.map { it.id to it.state })
        assertEquals("Hello", rig.host.sent.single().text)
        rig.composer.send()
        assertEquals(1, rig.heard<ComposerAction.Send>().size)
        rig.time.advance(420)
        rig.composer.store.send(ComposerAction.SaveDraft(Draft()))
        assertEquals(SendState.Sent, rig.composer.state.outgoing.single().state)
    }

    @Test fun `blank sends nothing, an attachment alone does`() {
        val rig = Rig()
        rig.type("   ")
        rig.composer.send()
        assertTrue(rig.host.sent.isEmpty())
        rig.composer.store.send(ComposerAction.PutAttachment(Attachment("a", AttachmentKind.File, "x.csv", problem = "Not accepted")))
        rig.composer.send()
        assertTrue(rig.host.sent.isEmpty())
        rig.composer.retryAttachment("a")
        rig.composer.send()
        assertEquals(listOf("a"), rig.host.sent.single().attachments.map { it.id })
        assertTrue(rig.composer.attachments.isEmpty())
    }

    @Test fun `what cannot leave stays`() {
        val rig = Rig()
        rig.host.ready = false
        rig.type("Hello")
        rig.composer.send()
        assertEquals("Hello", rig.composer.text.text.toString())
        assertTrue(rig.heard<ComposerAction.Send>().isEmpty())
    }

    @Test fun `during a run it follows the setting, a choice wins`() {
        val rig = Rig { it.copy(activity = RunActivity(true, followUp = FollowUp.Steer)) }
        rig.type("a")
        rig.composer.send()
        rig.type("b")
        rig.composer.send(SendMode.Restart)
        assertEquals(listOf(SendMode.Steer, SendMode.Restart), rig.host.sent.map { it.mode })
    }

    @Test fun `a chip alone is sent, but answers no question`() {
        val rig = Rig { it.copy(thread = it.thread.copy(context = listOf(dev.terncode.feature.composer.model.ContextChip("c", "Terminal 1")))) }
        assertTrue(rig.composer.canSend)
        rig.composer.answer("A question", "") { true }
        assertFalse(rig.composer.canSend)
        rig.composer.leaveAnswer()
        rig.composer.send()
        assertEquals(1, rig.host.sent.size)
    }

    @Test fun `without a run a long touch on send has nothing to offer`() {
        val idle = Rig()
        idle.type("a")
        assertFalse(idle.composer.hasSendChoices)
        idle.composer.sendMenu(Rect.Zero)
        assertFalse(idle.composer.overlays.isOpen)
        val running = Rig { it.copy(activity = RunActivity(true)) }
        running.type("a")
        assertTrue(running.composer.hasSendChoices)
        running.composer.sendMenu(Rect.Zero)
        assertTrue(running.composer.overlays.isOpen)
    }

    /** Decision 010: a message from the phone never turns planning into editing. */
    @Test fun `a thread keeps its own interaction mode whatever is chosen`() {
        val rig = Rig { it.copy(thread = ThreadSide(interactionMode = "plan")) }
        rig.composer.run.setAccess(Access.Full)
        rig.composer.run.reset()
        rig.composer.run.saveDefaults()
        rig.type("a")
        rig.composer.send()
        rig.source.change { it.copy(activity = RunActivity(true)) }
        rig.type("b")
        rig.composer.send(SendMode.Queue)
        assertEquals(listOf("plan", "plan"), rig.host.sent.map { it.interactionMode })
        assertEquals("plan", rig.source.state.value.thread.interactionMode)
    }

    @Test fun `what was never said is T3's default, and no command asks for a mode`() {
        val rig = Rig()
        rig.type("a")
        rig.composer.send()
        assertEquals("default", rig.host.sent.single().interactionMode)
        assertTrue(FakeComposerSource.suggest.commands.none { it.name == "plan" || it.name == "default" })
    }

    @Test fun `a retry keeps the id`() {
        val rig = Rig(FakeNet.Lost)
        rig.type("a")
        rig.composer.send()
        rig.time.advance(1400)
        rig.composer.store.send(ComposerAction.Retry("id0"))
        assertEquals(listOf("id0" to SendState.Sending), rig.composer.state.outgoing.map { it.id to it.state })
    }

    @Test fun `the draft is kept and taken back with its mentions`() {
        val draft = Draft("see @a.kt", listOf(Mention("@a.kt", "[a.kt](src/a.kt)")))
        val rig = Rig { it.copy(thread = ThreadSide(draft = draft)) }
        assertEquals("see @a.kt", rig.composer.text.text.toString())
        rig.composer.saveDraft()
        assertEquals(draft, rig.heard<ComposerAction.SaveDraft>().last().draft)
        rig.composer.send()
        assertEquals("see [a.kt](src/a.kt)", rig.host.sent.single().text)
        assertEquals(Draft(), rig.source.state.value.thread.draft)
    }

    @Test fun `a field that is open cannot save or send the draft discarded in the list`() {
        val words = Draft("see @a.kt", listOf(Mention("@a.kt", "[a.kt](src/a.kt)")))
        val now = MutableStateFlow(ComposerState("new", isNew = true, FakeCatalog.defaults, models = FakeCatalog.models(), thread = ThreadSide(draft = words)))
        val saved = ArrayList<Draft>()
        val source = object : ComposerSource {
            override val state = now
            override fun dispatch(action: ComposerAction) {
                if (action is ComposerAction.SaveDraft) saved += action.draft
            }
        }
        val composer = ComposerControl(source, overlays(), RecordingHost())
        val host = RecordingHost()
        val sending = ComposerControl(source, overlays(), host)
        now.value = now.value.copy(thread = ThreadSide(discards = 1))
        // Before the frame that shows it, as when the screen goes in the same moment.
        sending.send()
        assertTrue(host.sent.isEmpty(), "a late tap must not send the discarded draft")
        composer.leaveAnswer()
        composer.saveDraft()
        assertEquals("", composer.text.text.toString())
        assertEquals(listOf(Draft()), saved)
        // A second field began a new draft while this one was leaving.
        val newer = Draft("new task")
        now.value = now.value.copy(thread = ThreadSide(draft = newer, discards = 2))
        composer.saveDraft()
        assertEquals(newer, saved.last())
        composer.text.set("typed since")
        composer.saveDraft()
        assertEquals(Draft("typed since"), saved.last())
    }

    @Test fun `a new thread starts with T3's default`() {
        val new = FakeNewThread(VirtualTime().scope)
        val host = RecordingHost()
        val composer = ComposerControl(new.composer, overlays(), host)
        composer.text.set("Build it")
        composer.send()
        assertEquals(DEFAULT_INTERACTION_MODE, host.sent.single().interactionMode)
    }

    @Test fun `a new thread is started by its screen only`() {
        val time = VirtualTime()
        val new = FakeNewThread(time.scope)
        val host = RecordingHost()
        val composer = ComposerControl(new.composer, overlays(), host)
        composer.text.set("Build it")
        composer.send()
        assertEquals(1, host.sent.size)
        assertTrue(new.composer.heard.none { it is ComposerAction.Send })
    }
}

class OffersTest {
    @Test fun `picking a file writes its name and sends its link`() {
        val rig = Rig()
        rig.type("look at @index")
        rig.composer.focused = true
        assertEquals(ComposerAction.FindMentions("index"), rig.composer.wanted)
        rig.composer.accept(Suggestion.Path("src/billing/index.ts", false))
        assertEquals("look at @index.ts ", rig.composer.text.text.toString())
        rig.type(rig.composer.text.text.toString() + "and @ind")
        rig.composer.accept(Suggestion.Path("src/upload/index.ts", false))
        assertEquals("look at @index.ts and @src/upload/index.ts ", rig.composer.text.text.toString())
        rig.composer.send()
        assertEquals("look at [index.ts](src/billing/index.ts) and [index.ts](src/upload/index.ts)", rig.host.sent.single().text)
    }

    @Test fun `model commands act and leave no text`() {
        val rig = Rig()
        var opened = 0
        rig.composer.openModels = { opened++ }
        rig.composer.focused = true
        rig.type("/mod")
        val best = rig.composer.offers.first()
        assertEquals("model", best.label)
        rig.composer.accept(best)
        assertEquals(1, opened)
        assertEquals("", rig.composer.text.text.toString())
    }

    @Test fun `closed offers stay closed for that word`() {
        val rig = Rig()
        rig.composer.focused = true
        rig.type("/re")
        assertTrue(rig.composer.offers.isNotEmpty())
        rig.composer.dismissOffers()
        rig.type("/rev")
        assertTrue(rig.composer.offers.isEmpty())
        rig.composer.forget(null)
        assertTrue(rig.composer.offers.isNotEmpty())
        rig.composer.focused = false
        assertTrue(rig.composer.offers.isEmpty())
    }
}

class RunControlTest {
    @Test fun `every change is there when the tap returns`() {
        val rig = Rig()
        val run = rig.composer.run
        run.option("effort", OptionValue.Text("max"))
        assertEquals("Max", run.controls.effort?.value)
        run.setAccess(Access.Full)
        assertEquals(Access.Full, run.run.access)
        run.choose(ModelKey("codex", "sol"))
        assertEquals("GPT-6.2 Sol", run.model.name)
        assertEquals("Codex starts a fresh session and reads this thread first.", run.note)
        assertEquals("opus", run.state.models.recents.first().model)
        run.favorite(ModelKey("codex", "sol"))
        assertFalse(ModelKey("codex", "sol") in run.state.models.favorites)
        run.hide(ModelKey("codex", "astra"), true)
        assertTrue(ModelKey("codex", "astra") in run.state.models.hidden)
    }

    @Test fun `what did not change is not sent`() {
        val rig = Rig()
        rig.composer.run.setAccess(Access.Edits)
        rig.composer.run.choose(rig.composer.run.run.model.key)
        assertTrue(rig.heard<ComposerAction.SetRun>().isEmpty())
    }

    @Test fun `defaults`() {
        val rig = Rig()
        val run = rig.composer.run
        run.setAccess(Access.Full)
        run.reset()
        assertEquals(FakeCatalog.defaults, run.run)
        run.setAccess(Access.Full)
        run.saveDefaults()
        assertEquals(Access.Full, run.state.defaults.access)
    }

    @Test fun `a blocked thread keeps its provider`() {
        val rig = Rig { it.copy(models = FakeCatalog.models(ProviderSwitch.Blocked)) }
        assertFalse(rig.composer.run.choose(ModelKey("codex", "sol")))
        assertTrue(rig.heard<ComposerAction.SetRun>().isEmpty())
        assertTrue(rig.composer.run.choose(ModelKey("claude", "haiku")))
    }
}
