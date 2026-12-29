package dev.terncode.live

import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.thread.view.Queued
import dev.terncode.feature.thread.view.StopMark
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.RefusalKind
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Stop, and messages that are taken back out of the machine's queue. */
class RunOrdersTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    private fun rig(outbox: PlayedOutbox = PlayedOutbox()) = Rig(directory.toFile(), outbox).also { rigs += it }

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private val key = ThreadKey("env", "t")
    private val draftKey = Drafts.key("env", "t")

    private fun types(rig: Rig) = rig.played.sent.map { (ServerCatalog.parse(it.command.payload)["type"] as JsonPrimitive).contentOrNull }

    private class Shown(val rig: Rig, key: ThreadKey) {
        val thread = rig.onMain { LiveThread(rig.backend, key, NoTails, isNew = false) }
        val watch = thread.watch { _, _ -> }
        val stop get() = thread.frame.value.dock.stop
        fun queue(id: String) = thread.frame.value.dock.queue[id]
        fun tap(action: ThreadAction) = rig.onMain { thread.dispatch(action) }
    }

    private object NoTails : dev.terncode.feature.thread.view.TailStore {
        override fun read() = null
        override fun write(tail: dev.terncode.feature.thread.view.StoredTail) = Unit
    }

    private fun run(id: String, status: String, message: String? = null) =
        """{"id":"$id","threadId":"t","ordinal":1,"status":"$status","requestedAt":"2026-06-20T00:00:00.000Z"${message?.let { ""","userMessageId":"$it"""" }.orEmpty()}}"""

    private fun message(id: String, text: String, attachments: String = "", run: String? = null) =
        """{"id":"$id","threadId":"t",${run?.let { """"runId":"$it",""" }.orEmpty()}"role":"user","text":"$text","attachments":[$attachments],"createdAt":"2026-06-20T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"}"""

    private fun window(sequence: Int, runs: List<String>, messages: List<String> = emptyList()) =
        """{"kind":"snapshot","snapshotSequence":$sequence,"projection":{"thread":{"id":"t","projectId":"p","title":"T","modelSelection":{"instanceId":"ternFake","model":"tern-fast"},"runtimeMode":"approval-required","interactionMode":"default","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"},"runs":[${runs.joinToString(",")}],"messages":[${messages.joinToString(",")}],"runtimeRequests":[],"turnItems":[],"visibleTurnItems":[],"updatedAt":"u"},"hasMoreHistory":false}"""

    private fun shown(rig: Rig, vararg runs: String, messages: List<String> = emptyList()): Shown {
        rig.until("ready") { rig.machine.isOnline }
        val s = Shown(rig, key)
        rig.until("looked at") { "t" in rig.played.threads }
        rig.played.thread("t", window(5, runs.toList(), messages), PlayedMachine.SYNCED)
        rig.until("live") { !s.thread.frame.value.behind }
        return s
    }

    // Stop

    @Test
    fun `one stop at a time, and the strip says how far it is`() {
        val rig = rig().bring()
        val s = shown(rig, run("r1", "running"))
        assertNull(s.stop)
        rig.onMain {
            s.thread.dispatch(ThreadAction.Stop)
            assertEquals(StopMark("Stopping…"), s.stop, "in the state when the tap returns")
            s.thread.dispatch(ThreadAction.Stop)
        }
        rig.until("sent") { types(rig) == listOf("run.interrupt") }
        s.tap(ThreadAction.Stop)
        rig.settle()
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
        assertEquals(StopMark("Stopping…"), s.stop)
        val sent = rig.played.sent.single()
        // Sample the very frame that drops the command, before any posted follow-up can run.
        val atReceipt = CompletableFuture<StopMark?>()
        rig.machine.watch(object : MachineWatcher {
            override fun command(machine: Machine, threadId: String, commandId: String) {
                if (commandId == sent.command.commandId && machine.isConfirmed(commandId)) atReceipt.complete(s.stop)
            }
        }).use {
            rig.onSync { sent.reply(OutboxReply.Accepted(6)) }
            assertEquals(StopMark("Stopping…"), atReceipt.get(10, TimeUnit.SECONDS))
        }
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
        s.tap(ThreadAction.Stop)
        rig.settle()
        assertEquals(StopMark("Stopping…"), s.stop, "the machine has the order, and the run goes on")
        assertEquals(1, rig.played.sent.size)
        rig.played.thread("t", window(9, listOf(run("r1", "interrupted"))))
        rig.until("over") { s.stop == null }
    }

    /** T3 #45111: "Stop agent?" is asked once per run; a run that comes after asks again. */
    @Test
    fun `stop is confirmed once per run`() {
        val rig = rig().bring()
        val s = shown(rig, run("r1", "running"))
        assertEquals("T", s.thread.frame.value.dock.stopAsks)
        s.tap(ThreadAction.Stop)
        rig.until("sent") { rig.played.sent.size == 1 }
        assertNull(s.thread.frame.value.dock.stopAsks)
        rig.played.thread("t", window(9, listOf(run("r1", "interrupted"), run("r2", "running"))))
        rig.until("asks again") { s.thread.frame.value.dock.stopAsks == "T" }
    }

    @Test
    fun `a stop that is not heeded can be given again after a while`() {
        val rig = rig().bring()
        val s = shown(rig, run("r1", "running"))
        s.tap(ThreadAction.Stop)
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(6)) }
        rig.until("a button again", 14_000) { s.stop == null }
        s.tap(ThreadAction.Stop)
        rig.until("sent") { rig.played.sent.size == 2 }
    }

    @Test
    fun `a stop whose connection died is not confirmed`() {
        val rig = rig().bring()
        val s = shown(rig, run("r1", "running"))
        s.tap(ThreadAction.Stop)
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.played.lose(comesBack = false)
        rig.until("not confirmed") { s.stop == StopMark("Not confirmed") }
        s.tap(ThreadAction.Stop)
        rig.settle()
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
    }

    @Test
    fun `a stop without the machine waits for it, by its name`() {
        val rig = rig().bring()
        val s = shown(rig, run("r1", "running"))
        rig.played.lose(comesBack = false)
        rig.until("away") { !rig.machine.isOnline }
        s.tap(ThreadAction.Stop)
        rig.until("waits") { s.stop == StopMark("Waiting for Sandbox") }
    }

    @Test
    fun `a stop that fails is named, and the button is there again`() {
        val outbox = PlayedOutbox()
        val rig = rig(outbox).bring()
        val s = shown(rig, run("r1", "running"))
        outbox.isFull = true
        s.tap(ThreadAction.Stop)
        rig.until("said") { rig.notices == listOf("Stop could not be saved. Try again") && s.stop == null }
        outbox.isFull = false
        s.tap(ThreadAction.Stop)
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Refused("no such run", RefusalKind.PreviouslyRejected)) }
        rig.until("named") { rig.notices.any { it == "Stop: refused. no such run" } }
        rig.until("a button again") { s.stop == null }
    }

    @Test
    fun `with nothing running a stop says so`() {
        val rig = rig().bring()
        val s = shown(rig, run("r1", "completed"))
        s.tap(ThreadAction.Stop)
        rig.until("said") { rig.notices == listOf("Nothing is running") }
        assertTrue(rig.played.sent.isEmpty())
    }

    /** The user saw r1 running. By the time the sync thread looks, r1 is over and a queued message has started. */
    @Test
    fun `a stop is for the run that was on the screen`() {
        val rig = rig().bring()
        val s = shown(rig, run("r1", "running"), run("r2", "queued", "mq"))
        val busy = java.util.concurrent.CountDownLatch(1)
        rig.machine.sync.execute { busy.await(5, java.util.concurrent.TimeUnit.SECONDS) }
        rig.played.thread("t", window(9, listOf(run("r1", "completed"), run("r2", "running", "mq"))))
        s.tap(ThreadAction.Stop)
        busy.countDown()
        rig.settle()
        assertTrue(rig.played.sent.none { "r2" in it.command.payload }, "the other run is not stopped")
        rig.until("said") { rig.notices.lastOrNull() == "That run is over" && s.stop == null }
    }

    // The queue

    private val words = "first line\\n\\nsecond line"
    private val q = Queued("mq", "first line second line")

    private fun queued(rig: Rig, attachments: String = "") =
        shown(rig, run("r1", "running"), run("r2", "queued", "mq"), messages = listOf(message("mq", words, attachments)))

    @Test
    fun `the words come back when the machine has let go of the message, all of them, and not before`() {
        val rig = rig().bring()
        val s = queued(rig)
        rig.onMain {
            s.thread.dispatch(ThreadAction.EditQueued(q))
            assertTrue(s.queue("mq") != null, "no button when the tap returns")
            s.thread.dispatch(ThreadAction.EditQueued(q))
            s.thread.dispatch(ThreadAction.RemoveQueued(q))
        }
        rig.until("sent") { types(rig) == listOf("queued-run.cancel") }
        rig.settle()
        assertEquals("Taking back…", s.queue("mq"))
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size, "one order")
        assertNull(rig.backend.words.next(draftKey), "not yet")
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(6)) }
        rig.until("back") { rig.backend.words.next(draftKey) != null }
        assertEquals("first line\n\nsecond line", rig.backend.words.next(draftKey)!!.draft.text)
    }

    @Test
    fun `refused or uncertain means no words, until the thread says that the machine has let go`() {
        val rig = rig().bring()
        val s = queued(rig)
        s.tap(ThreadAction.EditQueued(q))
        rig.until("sent") { rig.played.sent.size == 1 }
        // T3 wraps "is not queued" in an error that says nothing for certain.
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Refused("Run r2 is not queued.", RefusalKind.Ambiguous)) }
        rig.until("not confirmed") { s.queue("mq") == "Not confirmed" }
        rig.settle()
        assertNull(rig.backend.words.next(draftKey))
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Refused("was rejected", RefusalKind.PreviouslyRejected)) }
        rig.until("named") { rig.notices.any { it.startsWith("Taking out of the queue: refused") } }
        rig.until("looked up") { rig.played.subscribed.count { it == "t" } >= 2 && "t" in rig.played.threads }
        rig.played.thread("t", PlayedMachine.SYNCED)
        rig.until("over") { rig.onSync { rig.machine.commands("t") }.isEmpty() && s.queue("mq") == null }
        rig.settle()
        assertNull(rig.backend.words.next(draftKey), "the message is still with the machine")
        // The order ended without a word of the machine. Only the run knows.
        rig.played.thread("t", window(9, listOf(run("r1", "running"), run("r2", "cancelled", "mq")), listOf(message("mq", words))))
        rig.until("back") { rig.backend.words.next(draftKey) != null }
        assertEquals("first line\n\nsecond line", rig.backend.words.next(draftKey)!!.draft.text)
        assertTrue(rig.backend.words["mq"]!!.isDoubtful, "cancelled is not proof")
    }

    /** The order ended without a word of the machine, and the message is still in the queue. */
    private fun unconfirmed(rig: Rig): Shown {
        val s = queued(rig)
        s.tap(ThreadAction.EditQueued(q))
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Refused("was rejected", RefusalKind.PreviouslyRejected)) }
        rig.until("over") { rig.onSync { rig.machine.commands("t") }.isEmpty() && s.queue("mq") == null }
        rig.settle()
        return s
    }

    /** T3 marks the run of a queued message cancelled when it gives the message to the run that is going on. The events come one by one. */
    @Test
    fun `a message that was steered into the run is delivered, and its words do not come back`() {
        val rig = rig().bring()
        unconfirmed(rig)
        rig.played.thread("t", window(9, listOf(run("r1", "running"), run("r2", "cancelled", "mq")), listOf(message("mq", words))))
        rig.settle()
        assertNull(rig.backend.words.next(draftKey), "not before what follows is here")
        rig.played.thread("t", window(10, listOf(run("r1", "running"), run("r2", "cancelled", "mq")), listOf(message("mq", words, run = "r1"))))
        rig.until("given up") { rig.backend.words["mq"] == null }
        Thread.sleep(3_300)
        assertNull(rig.backend.words.next(draftKey))
    }

    /** A window without the run: it is not queued any more, and the thread does not say what became of it. */
    @Test
    fun `words whose run is gone from the window come back with a warning`() {
        val rig = rig().bring()
        unconfirmed(rig)
        rig.played.thread("t", window(9, listOf(run("r1", "running"))))
        rig.until("back") { rig.backend.words.next(draftKey) != null }
        assertTrue(rig.backend.words["mq"]!!.isDoubtful)
        // Also for a process that comes after this one, until the field has taken them.
        rig.close()
        rigs.clear()
        val second = rig().bring()
        second.until("there") { second.backend.words.next(draftKey) != null }
        val composer = second.onMain { LiveComposer(second.backend, key) }
        second.onMain { composer.dispatch(dev.terncode.feature.composer.model.ComposerAction.Took("mq")) }
        second.until("said") { second.notices.any { "may have been delivered" in it } }
    }

    /** On the desktop, after the machine has let go of the message: a rolled back run that never started delivered nothing. */
    @Test
    fun `a rollback does not lose the words`() {
        val rig = rig().bring()
        unconfirmed(rig)
        rig.played.thread("t", window(9, listOf(run("r2", "rolled_back", "mq")), listOf(message("mq", words))))
        rig.until("rolled-back message in the composer") { rig.backend.words.next(draftKey) != null }
        assertEquals("first line\n\nsecond line", rig.backend.words.next(draftKey)!!.draft.text)
        assertTrue(rig.backend.words["mq"]!!.isDoubtful)
    }

    /** The machine took the order, and the thread does not show it yet. */
    @Test
    fun `a second edit of a message that came back does nothing`() {
        val rig = rig().bring()
        val s = queued(rig)
        s.tap(ThreadAction.EditQueued(q))
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(6)) }
        rig.until("back") { rig.backend.words.next(draftKey) != null }
        rig.backend.words.drop("mq") // the field has taken them
        s.tap(ThreadAction.EditQueued(q))
        rig.settle()
        assertEquals(1, rig.played.sent.size)
        assertNull(rig.backend.words["mq"])
    }

    /** An order that ended unconfirmed, and then the run goes on, or the user wants the message gone. */
    @Test
    fun `words of a message that the machine kept are given up when its run starts or the user removes it`() {
        for (removes in listOf(false, true)) {
            val rig = rig().bring()
            val s = queued(rig)
            s.tap(ThreadAction.EditQueued(q))
            rig.until("sent") { rig.played.sent.size == 1 }
            rig.onSync { rig.played.sent[0].reply(OutboxReply.Refused("was rejected", RefusalKind.PreviouslyRejected)) }
            rig.until("over") { rig.onSync { rig.machine.commands("t") }.isEmpty() && s.queue("mq") == null }
            rig.settle()
            assertEquals(WordsFrom.Queue, rig.backend.words["mq"]?.from, "kept while nobody knows")
            if (removes) s.tap(ThreadAction.RemoveQueued(q)) else rig.played.thread("t", window(9, listOf(run("r2", "running", "mq")), listOf(message("mq", words))))
            rig.until("given up") { rig.backend.words["mq"] == null }
            assertNull(rig.backend.words.next(draftKey))
            rig.close()
            rigs.clear()
            File(directory.toFile(), "words").deleteRecursively()
        }
    }

    @Test
    fun `an order that died on the way gives no words`() {
        val rig = rig().bring()
        val s = queued(rig)
        s.tap(ThreadAction.EditQueued(q))
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.played.lose(comesBack = false)
        rig.until("not confirmed") { s.queue("mq") == "Not confirmed" }
        s.tap(ThreadAction.EditQueued(q))
        rig.settle()
        assertEquals(1, rig.onSync { rig.machine.commands("t") }.size)
        assertNull(rig.backend.words.next(draftKey))
    }

    @Test
    fun `what cannot be taken back says why`() {
        val outbox = PlayedOutbox()
        val rig = rig(outbox).bring()
        val s = queued(rig, attachments = """{"id":"a","type":"image"}""")
        s.tap(ThreadAction.EditQueued(q))
        rig.until("attachments") { rig.notices.lastOrNull()?.contains("attachments") == true && s.queue("mq") == null }
        s.tap(ThreadAction.EditQueued(Queued("gone", "x")))
        rig.until("started") { rig.notices.lastOrNull() == "That message has started" }
        outbox.isFull = true
        s.tap(ThreadAction.RemoveQueued(q))
        rig.until("not saved") { rig.notices.lastOrNull() == "That could not be saved" && s.queue("mq") == null }
        outbox.isFull = false
        rig.played.lose(comesBack = false)
        rig.until("away") { !rig.machine.isOnline }
        s.tap(ThreadAction.RemoveQueued(q))
        rig.until("away") { rig.notices.lastOrNull() == "Not now: Sandbox is not there" }
        assertTrue(rig.onSync { rig.machine.commands("t") }.isEmpty())
        assertNull(rig.backend.words["mq"])
    }

    @Test
    fun `removing gives no words`() {
        val rig = rig().bring()
        val s = queued(rig)
        s.tap(ThreadAction.RemoveQueued(q))
        rig.until("sent") { rig.played.sent.size == 1 }
        assertEquals("Removing…", s.queue("mq"))
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(6)) }
        rig.until("done") { rig.onSync { rig.machine.commands("t") }.isEmpty() }
        rig.settle()
        assertNull(rig.backend.words.next(draftKey))
        assertEquals("Removing…", s.queue("mq"), "no buttons while the thread still shows the removed message")
        rig.played.thread("t", window(9, listOf(run("r2", "cancelled", "mq"))))
        rig.until("out of the queue") { s.queue("mq") == null }
    }

    @Test
    fun `an edit saved after removal stays in the field while the thread still says queued`() {
        val rig = rig().bring()
        val s = queued(rig)
        s.tap(ThreadAction.RemoveQueued(q))
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent.single().reply(OutboxReply.Accepted(6)) }
        rig.until("removed") { rig.onSync { rig.machine.commands("t") }.isEmpty() }
        s.tap(ThreadAction.ReviseQueued(q, "late edit"))
        rig.until("edit resolved") { rig.played.sent.size > 1 || rig.backend.words.next(draftKey) != null }
        assertEquals(listOf("queued-run.cancel"), types(rig))
        assertEquals("late edit", rig.backend.words.next(draftKey)?.draft?.text)
    }

    /** The process ends after the order was stored. Whether the words come back is the thread's word. */
    @Test
    fun `after the process has died the thread says whether the machine has let go`() {
        for ((status, comesBack) in listOf("cancelled" to true, "running" to false, "completed" to false)) {
            val first = rig()
            first.bring()
            assertTrue(first.backend.words.put(KeptWord("mq", key, draftKey, dev.terncode.feature.composer.model.Draft("mine"), WordsFrom.Queue)))
            first.close()
            rigs.clear()
            val second = rig().bring()
            second.settle()
            assertNull(second.backend.words.next(draftKey), "not before the thread was asked")
            shown(second, run("r2", status, "mq"), messages = listOf(message("mq", words)))
            second.until("resolved") { if (comesBack) second.backend.words.next(draftKey) != null else second.backend.words["mq"] == null }
            assertEquals(if (comesBack) "mine" else null, second.backend.words.next(draftKey)?.draft?.text, status)
            second.close()
            rigs.clear()
            File(directory.toFile(), "words").deleteRecursively()
        }
    }

    /** The order was acknowledged, and another event of the thread is here before the one that says cancelled. */
    @Test
    fun `after the process has died a run that still looks queued decides nothing`() {
        val first = rig()
        first.bring()
        assertTrue(first.backend.words.put(KeptWord("mq", key, draftKey, dev.terncode.feature.composer.model.Draft("mine"), WordsFrom.Queue)))
        first.close()
        rigs.clear()
        val second = rig().bring()
        shown(second, run("r2", "queued", "mq"), messages = listOf(message("mq", words)))
        second.settle()
        assertNull(second.backend.words.next(draftKey))
        second.played.thread("t", window(9, listOf(run("r2", "cancelled", "mq")), listOf(message("mq", words))))
        second.until("back") { second.backend.words.next(draftKey)?.draft?.text == "mine" }
    }

    @Test
    fun `a removed file of a queued message is left out and the others go again, since the edit replaces them all`() {
        val rig = rig().bring()
        val files = """{"type":"image","id":"a1","name":"one.png","mimeType":"image/png","sizeBytes":3},{"type":"file","id":"a2","name":"two.txt","mimeType":"text/plain","sizeBytes":4}"""
        val s = queued(rig, files)
        s.tap(ThreadAction.ReviseQueued(q, "only words"))
        rig.until("sent") { rig.played.sent.size == 1 }
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(6)) }
        s.tap(ThreadAction.ReviseQueued(q, "one file less", kept = listOf("a2")))
        rig.until("sent again") { rig.played.sent.size == 2 }
        val (words, less) = rig.played.sent.map { ServerCatalog.parse(it.command.payload) }
        assertTrue("attachments" !in words, "words alone keep the files as they are")
        val kept = less["attachments"] as kotlinx.serialization.json.JsonArray
        assertEquals(listOf("a2"), kept.map { ((it as kotlinx.serialization.json.JsonObject)["id"] as JsonPrimitive).content })
        assertEquals("text/plain", ((kept[0] as kotlinx.serialization.json.JsonObject)["mimeType"] as JsonPrimitive).content)
    }

    @Test
    fun `a file added to a queued message goes after those it has, and an edit that comes too late is back in the field, whole`() {
        val uploads = PlayedUploads()
        val rig = Rig(directory.toFile(), uploads = uploads).also { rigs += it }.bring()
        val s = queued(rig, """{"type":"file","id":"a1","name":"one.txt","mimeType":"text/plain","sizeBytes":3}""")
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        fun add(name: String) {
            rig.onMain {
                composer.dispatch(ComposerAction.EditQueued("mq"))
                rig.backend.attachments.add(QueuedEdit.key(key, "mq"), listOf { Picked(name, "text/plain") { "bytes".byteInputStream() } })
            }
            rig.until("going up") { uploads.jobs.lastOrNull()?.upload?.name == name }
            rig.onSync { uploads.jobs.last().done(dev.terncode.net.Uploaded.Done("up-$name")) }
            rig.until("up") { composer.state.value.thread.editFiles.singleOrNull()?.remoteId != null }
            assertTrue(composer.state.value.thread.attachments.isEmpty(), "the draft does not have it")
        }
        fun save(words: String) = rig.onMain {
            s.thread.dispatch(ThreadAction.ReviseQueued(q, words, kept = listOf("a1")))
            composer.dispatch(ComposerAction.EditQueued(null))
        }
        add("two.txt")
        save("with two")
        rig.until("sent") { rig.played.sent.size == 1 }
        val all = ServerCatalog.parse(rig.played.sent[0].command.payload)["attachments"] as kotlinx.serialization.json.JsonArray
        assertEquals(listOf("a1", "up-two.txt"), all.map { ((it as kotlinx.serialization.json.JsonObject)["id"] as JsonPrimitive).content })
        assertTrue(uploads.released.isEmpty(), "the machine needs it")
        rig.onSync { rig.played.sent[0].reply(OutboxReply.Accepted(6)) }

        add("three.txt")
        rig.played.thread("t", window(9, listOf(run("r1", "completed"), run("r2", "running", "mq")), listOf(message("mq", words))))
        rig.until("started") { rig.onSync { rig.machine.hub.session("t")?.state?.data?.records?.runs.orEmpty().let { all -> all.isNotEmpty() && all.none { it.status == dev.terncode.protocol.model.RunStatus.Queued } } } }
        save("too late")
        rig.until("back") { rig.backend.words.next(draftKey)?.draft?.text == "too late" }
        assertEquals(listOf("three.txt"), composer.state.value.thread.attachments.map { it.name })
        assertEquals(1, rig.played.sent.size)
        assertTrue(rig.problems.isEmpty()) { "an observer failed: ${rig.problems}" }
        rig.onMain { composer.close() }
    }
}
