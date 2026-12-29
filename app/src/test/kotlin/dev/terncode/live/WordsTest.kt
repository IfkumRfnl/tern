package dev.terncode.live

import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.outbox.OutboxReply
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

/** Words are never lost, never in two places, and never in the field while the machine may have them. */
class WordsTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    private fun rig(outbox: PlayedOutbox = PlayedOutbox()) = Rig(directory.toFile(), outbox).also { rigs += it }

    @AfterEach
    fun close() {
        SentCommands.reading = {}
        rigs.forEach { runCatching { it.close() } }
    }

    private val key = ThreadKey("env", "t")
    private val draftKey = Drafts.key("env", "t")

    private fun message(id: String, text: String = "hello") = OutgoingMessage(id, Draft(text))

    private fun states(c: LiveComposer) = c.state.value.outgoing.map { it.id to it.state }

    private fun given(c: LiveComposer) = c.state.value.thread.given

    private fun ready(outbox: PlayedOutbox = PlayedOutbox()) = rig(outbox).bring().also { r -> r.until("ready") { r.machine.isOnline } }

    // Edit

    @Test
    fun `a message that was delivered cannot be edited, whatever the screen still shows`() {
        val rig = ready()
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(6)) }
        // The tap falls between the machine's word and the next frame: the main thread still has the bubble.
        rig.onMain {
            composer.dispatch(ComposerAction.Retry("m1"))
            rig.played.thread("t", PlayedMachine.window("t", 9, listOf("m1")), PlayedMachine.SYNCED)
            rig.onSync { }
            composer.dispatch(ComposerAction.TakeBack("m1"))
        }
        rig.until("delivered") { rig.onSync { rig.machine.commands("t") }.isEmpty() }
        // As if it were still drawn.
        MessageOrders(rig.backend, rig.backend.sends(key)) { }.takeBack("m1", Draft("hello"))
        rig.until("said") { rig.notices.any { it == "It has been delivered, so it cannot be edited" } }
        rig.settle()
        assertNull(given(composer))
        assertNull(rig.backend.words["m1"])
        assertEquals(1, rig.played.sent.size)
        MessageOrders(rig.backend, rig.backend.sends(key)) { }.discard("m1", true)
        rig.until("said") { rig.notices.any { it == "It has been delivered" } }
    }

    @Test
    fun `what was dropped as not sent is dropped only if it was not sent`() {
        val rig = ready()
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.lose(comesBack = true)
        rig.until("again there") { rig.machine.isOnline && rig.played.subscribed.count { it == "t" } >= 2 && "t" in rig.played.threads }
        // Nobody can be asked: the outbox would let it go.
        rig.played.refuseThread("t")
        rig.until("let go", 15_000) { rig.onSync { rig.machine.commands("t").single().canDiscard } }
        MessageOrders(rig.backend, rig.backend.sends(key)) { }.discard("m1", isTold = false)
        rig.until("said") { rig.notices.any { it == "It may have been delivered by now" } }
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
        MessageOrders(rig.backend, rig.backend.sends(key)) { }.discard("m1", isTold = true)
        rig.until("dropped") { rig.onSync { rig.machine.commands("t") }.isEmpty() }
    }

    @Test
    fun `offline words wait, and can be edited or dropped`() {
        val rig = ready()
        rig.played.lose(comesBack = false)
        rig.until("away") { !rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain {
            composer.dispatch(ComposerAction.Send(message("m1", "one")))
            composer.dispatch(ComposerAction.Send(message("m2", "two")))
        }
        rig.until("wait") { states(composer) == listOf("m1" to SendState.Waiting, "m2" to SendState.Waiting) }
        assertEquals("Sandbox", composer.state.value.outgoing[0].note)
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("back") { given(composer)?.draft?.text == "one" }
        rig.onMain { composer.dispatch(ComposerAction.Discard("m2")) }
        rig.until("gone") { states(composer).isEmpty() }
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
        rig.played.isThere = true
        rig.onSync { rig.machine.retryNow() }
        rig.until("there") { rig.machine.isOnline }
        rig.settle()
        assertTrue(rig.played.sent.isEmpty(), "neither is sent")
    }

    @Test
    fun `the words are on the disk before the outbox lets go, and stay there until the field has them`() {
        val outbox = PlayedOutbox()
        val rig = ready(outbox)
        rig.played.lose(comesBack = false)
        rig.until("away") { !rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1", "precious"))) }
        rig.until("waits") { states(composer) == listOf("m1" to SendState.Waiting) }
        // The outbox cannot let go of it: then nothing has happened.
        outbox.isFull = true
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("said") { rig.notices.isNotEmpty() }
        assertNull(given(composer))
        assertNull(rig.backend.words["m1"])
        outbox.isFull = false
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("back") { given(composer) != null }
        val disk = KeptWords(File(directory.toFile(), "words")).also { it.load() }
        assertEquals("precious", disk["m1"]?.draft?.text, "a process that dies now has them")
        rig.onMain {
            composer.dispatch(ComposerAction.SaveDraft(Draft("precious")))
            composer.dispatch(ComposerAction.Took("m1"))
        }
        rig.until("taken") { given(composer) == null }
        rig.backend.drafts.flush()
        assertEquals("precious", Drafts(File(directory.toFile(), "drafts")).also { it.load() }[draftKey].text)
    }

    /** The writer was slow, and what it does for the message that went into the outbox comes after its words were taken back. */
    @Test
    fun `a late word about a message that was stored takes no words that came back since`() {
        val words = KeptWords(File(directory.toFile(), "words"))
        assertTrue(words.put(KeptWord("m1", key, draftKey, Draft("one"), WordsFrom.Outbox)))
        words.ready("m1")
        words.drop("m1", WordsFrom.Unsent)
        assertEquals("one", words.next(draftKey)?.draft?.text)
        // Nor does one that only wants to keep it make it wait again.
        assertTrue(words.put(KeptWord("m1", key, draftKey, Draft("one"), WordsFrom.Unsent), ifAbsent = true))
        assertEquals("one", words.next(draftKey)?.draft?.text)
        words.drop("m1")
        assertNull(words.next(draftKey))
        val rig = ready()
        val slow = java.util.concurrent.CountDownLatch(1)
        rig.played.lose(comesBack = false)
        rig.until("away") { !rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.backend.drafts.afterwards { slow.await() }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1", "one"))) }
        rig.until("waits") { states(composer) == listOf("m1" to SendState.Waiting) }
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("back") { given(composer) != null }
        slow.countDown()
        rig.backend.drafts.flush()
        assertEquals("one", given(composer)?.draft?.text)
    }

    @Test
    fun `where the words cannot be kept the outbox keeps the message`() {
        File(directory.toFile(), "words").writeText("a file where the folder should be")
        val rig = ready()
        rig.played.lose(comesBack = false)
        rig.until("away") { !rig.machine.isOnline }
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("waits") { states(composer) == listOf("m1" to SendState.Waiting) }
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("said") { rig.notices.any { it == "The words could not be saved" } }
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
        assertNull(given(composer))
    }

    @Test
    fun `after the process has died the outbox says where the words are`() {
        val outbox = PlayedOutbox()
        val first = ready(outbox)
        first.played.lose(comesBack = false)
        first.until("away") { !first.machine.isOnline }
        val composer = first.onMain { LiveComposer(first.backend, key) }
        first.onMain { composer.dispatch(ComposerAction.Send(message("there", "in the outbox"))) }
        first.until("stored") { first.onSync { first.machine.commands("t") }.size == 1 }
        // It died between the file and the outbox's word, and for the other one after it.
        first.backend.words.put(KeptWord("there", key, draftKey, Draft("in the outbox"), WordsFrom.Outbox))
        first.backend.words.put(KeptWord("gone", key, draftKey, Draft("let go"), WordsFrom.Outbox))
        first.backend.words.put(KeptWord("unsent", key, Drafts.NEW, Draft("never stored"), WordsFrom.Unsent))
        first.close()
        rigs.clear()
        val second = rig(outbox).bring(start = false)
        second.backend.start()
        second.until("resolved") { second.backend.words.next(draftKey) != null && second.backend.words.next(Drafts.NEW) != null && second.backend.words["there"] == null }
        assertEquals("let go", second.backend.words.next(draftKey)!!.draft.text)
        assertEquals("never stored", second.backend.words.next(Drafts.NEW)!!.draft.text)
        val again = second.onMain { LiveComposer(second.backend, key) }
        assertEquals("let go", given(again)?.draft?.text)
    }

    @Test
    fun `damaged files of words are as if they were not there`() {
        val folder = File(directory.toFile(), "words")
        assertTrue(KeptWords(folder).put(KeptWord("m", key, draftKey, Draft("x", listOf(Mention("@a", "[a](b)"))), WordsFrom.Outbox, true)))
        val file = folder.listFiles()!!.single()
        val whole = file.readBytes()
        assertEquals("[a](b)", KeptWords(folder).also { it.load() }.next(draftKey)!!.draft.mentions.single().wire)
        for (cut in listOf(0, 3, 9, whole.size / 2, whole.size - 1)) {
            file.writeBytes(whole.copyOf(cut))
            assertNull(KeptWords(folder).also { it.load() }.next(draftKey), "$cut bytes")
        }
        file.writeBytes(whole.also { it[whole.size - 3] = 99 })
        assertNull(KeptWords(folder).also { it.load() }.next(draftKey))
    }

    // Sends outlive the screen

    @Test
    fun `a message that could not be stored is there again when the thread is opened again`() {
        val outbox = PlayedOutbox()
        val rig = ready(outbox)
        outbox.isFull = true
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { composer.dispatch(ComposerAction.Send(message("m1", "kept"))) }
        rig.until("not sent") { states(composer) == listOf("m1" to SendState.NotSent) }
        rig.onMain { composer.close() }
        rig.settle()
        val again = rig.onMain { LiveComposer(rig.backend, key) }
        assertEquals(listOf("m1" to SendState.NotSent), states(again))
        assertEquals("kept", again.state.value.outgoing.single().draft.text)
        outbox.isFull = false
        rig.onMain { again.dispatch(ComposerAction.Retry("m1")) }
        rig.until("sent") { rig.played.sent.map { it.command.messageId } == listOf("m1") }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(1)) }
        rig.until("kept no more") { rig.backend.words["m1"] == null }
    }

    @Test
    fun `a screen that opens shows what was sent, also before it has seen the outbox`() {
        val rig = ready()
        val first = rig.onMain { LiveComposer(rig.backend, key) }
        rig.onMain { first.dispatch(ComposerAction.Send(message("m1"))) }
        rig.until("sent") { rig.played.sent.size == 1 }
        val gate = java.util.concurrent.CountDownLatch(1)
        rig.machine.sync.execute { gate.await() }
        rig.onMain {
            val second = LiveComposer(rig.backend, key)
            assertEquals(listOf("m1"), second.state.value.outgoing.map { it.id })
            gate.countDown()
        }
        rig.settle()
        assertEquals(listOf("m1" to SendState.Sending), states(rig.onMain { LiveComposer(rig.backend, key) }.also { rig.settle() }))
    }

    @Test
    fun `and after a start its words are in the field`() {
        val outbox = PlayedOutbox()
        val first = ready(outbox)
        outbox.isFull = true
        val composer = first.onMain { LiveComposer(first.backend, key) }
        first.onMain {
            composer.dispatch(ComposerAction.Send(message("m1", "kept")))
            // Another thought is begun meanwhile: neither takes the other's place.
            composer.dispatch(ComposerAction.SaveDraft(Draft("another")))
        }
        first.until("kept") { first.backend.words["m1"] != null }
        first.close()
        rigs.clear()
        outbox.isFull = false
        val second = rig(outbox)
        second.backend.load()
        second.bring()
        val again = second.onMain { LiveComposer(second.backend, key) }
        second.until("back") { given(again)?.draft?.text == "kept" }
        assertEquals("another", again.state.value.thread.draft.text)
    }

    @Test
    fun `a thread that was never made gives its words back to the new thread`() {
        val outbox = PlayedOutbox()
        val rig = rig(outbox).live(PlayedMachine.row("other"))
        rig.played.httpThread = { ThreadLoad.Missing }
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("the models") { source.composer.state.value.run.model.model == "tern-fast" }
        outbox.isFull = true
        val ref = rig.onMain { source.launch(message("m1", "Build it")) }
        val composer = rig.onMain { LiveComposer(rig.backend, ThreadKey(ref.environmentId, ref.threadId)) }
        rig.until("not sent") { states(composer) == listOf("m1" to SendState.NotSent) }
        assertNull(source.composer.state.value.thread.given, "while its screen is there it is there")
        rig.onMain { composer.close() }
        rig.until("back") { source.composer.state.value.thread.given?.draft?.text == "Build it" }
        rig.onMain {
            source.composer.dispatch(ComposerAction.SaveDraft(Draft("Build it")))
            source.composer.dispatch(ComposerAction.Took("m1"))
        }
        rig.until("taken") { source.composer.state.value.thread.given == null }
        val again = rig.onMain { LiveComposer(rig.backend, ThreadKey(ref.environmentId, ref.threadId)) }
        assertTrue(states(again).isEmpty(), "not in two places")
    }

    @Test
    fun `a thread whose making waits keeps its place when its first message is edited`() {
        val rig = rig().live(PlayedMachine.row("other"))
        rig.played.httpThread = { ThreadLoad.Missing }
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("the models") { source.composer.state.value.run.model.model == "tern-fast" }
        rig.played.lose(comesBack = false)
        rig.until("away") { !rig.machine.isOnline }
        val ref = rig.onMain { source.launch(message("m1", "Build it")) }
        val made = ThreadKey(ref.environmentId, ref.threadId)
        val composer = rig.onMain { LiveComposer(rig.backend, made) }
        rig.until("waits") { states(composer) == listOf("m1" to SendState.Waiting) }
        rig.onMain { composer.dispatch(ComposerAction.TakeBack("m1")) }
        rig.until("back") { given(composer)?.draft?.text == "Build it" }
        assertEquals(listOf("thread.create"), rig.onSync { rig.machine.commands(made.threadId) }.map { SentCommands.head(it)!!.type }, "the next words go to this thread")
    }

    // Drafts

    @Test
    fun `a new thread's draft is dropped only by the launch that held it`() {
        val d = Drafts(File(directory.toFile(), "d"))
        d.save(Drafts.NEW, Draft("first"))
        val a = d.hold(Drafts.NEW, Draft("first"))
        d.save(Drafts.NEW, Draft())
        val other = d.hold("env/t", Draft("x"))
        d.sent("env/t", other)
        // Somebody who never held it.
        d.sent(Drafts.NEW, 999)
        d.flush()
        fun disk() = Drafts(File(directory.toFile(), "d")).also { it.load() }[Drafts.NEW].text
        assertEquals("first", disk())
        d.sent(Drafts.NEW, a)
        d.flush()
        assertEquals("", disk())
    }

    @Test
    fun `words that were sent faster than they were saved are on the disk until the outbox has them`() {
        val d = Drafts(File(directory.toFile(), "d"))
        val token = d.hold("k", Draft("quick"))
        d.flush()
        assertEquals("quick", Drafts(File(directory.toFile(), "d")).also { it.load() }["k"].text)
        d.sent("k", token)
        d.flush()
        assertEquals("", Drafts(File(directory.toFile(), "d")).also { it.load() }["k"].text)
    }

    // The main thread reads no JSON

    @Test
    fun `no payload is read and no file is made on the thread of the tap`() {
        val readers = CopyOnWriteArrayList<String>()
        SentCommands.reading = { readers += Thread.currentThread().name }
        val rig = ready()
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        for (n in 1..5) {
            rig.onMain { composer.dispatch(ComposerAction.Send(message("m$n"))) }
            rig.settle()
            rig.onMain { composer.dispatch(ComposerAction.SaveDraft(Draft("x$n"))) }
            rig.onMain { rig.backend.choices.star(dev.terncode.feature.composer.model.ModelKey("a", "b"), n % 2 == 0) }
        }
        assertTrue(readers.isNotEmpty())
        assertFalse("main" in readers, readers.toString())
        val makers = CopyOnWriteArrayList<String>()
        val tasks = ArrayList<Runnable>()
        val choices = dev.terncode.live.Choices(File(directory.toFile(), "c").apply { mkdirs() }, Executor { tasks += it })
        choices.encoding = { makers += Thread.currentThread().name }
        choices.star(dev.terncode.feature.composer.model.ModelKey("a", "b"), true)
        choices.star(dev.terncode.feature.composer.model.ModelKey("a", "c"), true)
        assertTrue(makers.isEmpty(), "the tap makes one object")
        assertEquals(1, tasks.size, "and one file for both")
        Thread({ tasks.forEach { it.run() } }, "writer").apply { start() }.join()
        assertEquals(listOf("writer"), makers)
    }
}
