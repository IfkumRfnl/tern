package dev.terncode.live

import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.net.MachineUploads
import dev.terncode.net.Upload
import dev.terncode.net.Uploaded
import dev.terncode.sync.Cancellable
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The machine's shelf of files, played by the test. */
internal class PlayedUploads : MachineUploads {
    class Job(val upload: Upload, val bytes: String, val done: (Uploaded) -> Unit) {
        var isCancelled = false
    }

    val jobs = CopyOnWriteArrayList<Job>()
    val released = CopyOnWriteArrayList<String>()

    override fun upload(upload: Upload, progress: (Int) -> Unit, done: (Uploaded) -> Unit): Cancellable {
        val job = Job(upload, upload.file.readText(), done)
        jobs += job
        progress(50)
        return Cancellable { job.isCancelled = true }
    }

    override fun release(attachmentId: String) {
        released += attachmentId
    }

    override fun stop() = Unit

    val downloads = CopyOnWriteArrayList<String>()

    @Volatile
    var gives: String? = "picture"

    override fun download(attachmentId: String, name: String, into: File, done: (Boolean) -> Unit): Cancellable {
        downloads += attachmentId
        gives?.let { into.writeText(it) }
        done(gives != null)
        return Cancellable { }
    }
}

class AttachTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()
    private val outbox = PlayedOutbox()
    private val uploads = PlayedUploads()
    private val key = ThreadKey("env", "t")
    private val draft = Drafts.key("env", "t")

    private fun rig() = Rig(directory.toFile(), outbox, uploads = uploads).also { rigs += it }

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private fun composer(rig: Rig) = rig.onMain { LiveComposer(rig.backend, key) }

    private fun Rig.pick(vararg names: String) = onMain { backend.attachments.add(draft, names.map { name -> { Picked(name, if (name.endsWith("png")) "image/png" else "text/plain") { "bytes of $name".byteInputStream() } } }) }

    private fun files() = File(directory.toFile(), "attached").listFiles().orEmpty().map { it.name }.filter { it != "index" && !it.endsWith(".new") }

    private fun done(rig: Rig, at: Int, id: String) = rig.onSync { uploads.jobs[at].done(Uploaded.Done(id)) }

    private fun send(rig: Rig, c: LiveComposer, id: String = "m-1", text: String = "words") =
        rig.onMain { c.dispatch(ComposerAction.Send(OutgoingMessage(id, Draft(text), c.state.value.thread.attachments))) }

    @Test
    fun `what is picked goes up while the user writes, leaves with the message, and nothing of it stays on the phone`() {
        val rig = rig().live(PlayedMachine.row("t"))
        val c = composer(rig)
        rig.pick("a.png", "log.txt")
        rig.until("uploads") { uploads.jobs.size == 2 }
        assertEquals(listOf("bytes of a.png", "bytes of log.txt").toSet(), uploads.jobs.map { it.bytes }.toSet())
        rig.until("shown") { c.state.value.thread.attachments.let { all -> all.size == 2 && all.all { it.uploading && it.progress == 50 && it.remoteId == null } } }
        for (j in uploads.jobs.toList()) rig.onSync { j.done(Uploaded.Done("up-${j.upload.name}")) }
        rig.until("up") { c.state.value.thread.attachments.all { it.remoteId == "up-${it.name}" && !it.uploading } }
        assertEquals(setOf("a.png" to AttachmentKind.Image, "log.txt" to AttachmentKind.File), c.state.value.thread.attachments.map { it.name to it.kind }.toSet())
        send(rig, c)
        assertTrue(c.state.value.thread.attachments.isEmpty())
        assertEquals(2, c.state.value.outgoing.single().attachments.size)
        rig.until("sent") { rig.played.sent.isNotEmpty() }
        val payload = rig.played.sent.single().command.payload
        assertTrue("\"id\":\"up-a.png\",\"name\":\"a.png\",\"mimeType\":\"image/png\",\"sizeBytes\":14" in payload, payload)
        rig.settle()
        assertEquals(2, files().size, "they stay until the outbox is done with the message")
        rig.onSync { rig.played.sent.single().reply(dev.terncode.sync.outbox.OutboxReply.Accepted(1)) }
        rig.played.thread("t", PlayedMachine.window("t", messages = listOf("m-1")), PlayedMachine.SYNCED)
        rig.until("gone with the message") { files().isEmpty() }
        assertTrue(uploads.released.isEmpty())
    }

    @Test
    fun `a process that dies loses none, and what the outbox has is not in the field again`() {
        val first = rig().live(PlayedMachine.row("t"))
        val c = composer(first)
        first.pick("a.txt")
        first.until("upload") { uploads.jobs.size == 1 }
        done(first, 0, "up-1")
        first.until("up") { c.state.value.thread.attachments.singleOrNull()?.remoteId == "up-1" }
        first.pick("b.txt")
        first.until("second") { uploads.jobs.size == 2 }
        first.settle()
        first.close()
        rigs.clear()

        val second = rig().live(PlayedMachine.row("t"))
        val again = composer(second)
        second.until("both") { again.state.value.thread.attachments.size == 2 }
        assertEquals("up-1", again.state.value.thread.attachments.first { it.name == "a.txt" }.remoteId, "it is on the machine already")
        second.until("the other goes up anew") { uploads.jobs.size == 3 }
        assertEquals("bytes of b.txt", uploads.jobs.last().bytes)
        done(second, 2, "up-2")
        second.until("up") { again.state.value.thread.attachments.all { it.remoteId != null } }
        // Taken by a message that the outbox has when the process dies before the files are forgotten.
        second.onSync { second.backend.attachments.take(draft, "m-9", again.state.value.thread.attachments, "env") }
        second.settle()
        second.onSync { second.machine.submit(dev.terncode.feature.composer.sync.Payloads.message("t", dev.terncode.feature.composer.sync.OutgoingText("x", null, dev.terncode.feature.composer.model.SendMode.Start)), "m-9") }
        second.close()
        rigs.clear()
        val third = rig().live(PlayedMachine.row("t"))
        val last = composer(third)
        third.settle()
        assertEquals(2, files().size, "the outbox has the message")
        assertTrue(last.state.value.thread.attachments.isEmpty())
    }

    private fun source(rig: Rig) = rig.onMain { LiveNewThread(rig.backend) }

    private fun Rig.pickNew(name: String) = onMain { backend.attachments.add(Drafts.NEW, listOf({ Picked(name, "text/plain") { "bytes of $name".byteInputStream() } })) }

    /** Two machines, each with a project and a shelf of its own. */
    private fun two(): Pair<Rig, PlayedUploads> {
        val other = PlayedUploads()
        val rig = rig().live(PlayedMachine.row("t"))
        val first = rig.played
        val one = rig.machine
        rig.uploads = other
        rig.bring("env2", start = false)
        rig.until("the second") { rig.machine.isOnline && rig.played.shellSink != null }
        rig.played.shell(PlayedMachine.snapshot(PlayedMachine.row("t")), PlayedMachine.SYNCED)
        rig.until("both") { rig.backend.inbox.state.value.let { s -> s.projects.map { it.environmentId }.toSet() == setOf("env", "env2") && s.environments.all { it.link.online } } }
        this.first = first
        assertEquals("env", one.id)
        return rig to other
    }

    private lateinit var first: PlayedMachine

    @Test
    fun `the project suggested for a draft with a file cannot follow another machine online`() {
        val (rig, other) = two()
        val s = source(rig)
        val here = checkNotNull(s.state.value.project)
        val (mine, theirs) = if (here.environmentId == "env") uploads to other else other to uploads
        rig.pickNew("stays.txt")
        rig.until("upload") { mine.jobs.size == 1 }
        mine.jobs.single().done(Uploaded.Done("up-here"))
        rig.until("saved") { s.composer.state.value.thread.attachments.singleOrNull()?.remoteId == "up-here" }
        (if (here.environmentId == "env") first else rig.played).lose(comesBack = false)
        rig.until("offline") { rig.backend.inbox.environment(here.environmentId)?.link?.online == false }
        rig.settle()
        assertTrue(theirs.jobs.isEmpty(), "a connection change uploaded a file to another machine")
        assertEquals(here, s.state.value.project)
    }

    @Test
    fun `a local file waiting to upload remembers its machine when only another comes back`() {
        val before = rig().live(PlayedMachine.row("t"))
        val original = source(before)
        before.pickNew("waiting.txt")
        before.until("pending") { uploads.jobs.size == 1 && original.composer.state.value.thread.attachments.size == 1 }
        before.settle()
        before.close()
        rigs.clear()

        Rig(directory.toFile(), uploads = uploads).live(PlayedMachine.row("t")).use { same ->
            val reopened = source(same)
            same.until("resumes on its own machine") { uploads.jobs.size == 2 }
            assertEquals("env", reopened.state.value.project?.environmentId)
        }

        val other = PlayedUploads()
        val after = Rig(directory.toFile(), uploads = other).also { rigs += it }
        after.backend.load()
        after.bring("env2")
        after.until("the other machine") { after.machine.isOnline && after.played.shellSink != null }
        after.played.shell(PlayedMachine.snapshot(PlayedMachine.row("t")), PlayedMachine.SYNCED)
        after.until("its project") { after.backend.inbox.state.value.projects.any { it.environmentId == "env2" } }
        var scratch: String? = null
        val s = after.onMain { LiveNewThread(after.backend, noProject = { scratch = it }) }
        after.settle()
        assertTrue(other.jobs.isEmpty(), "opening the draft uploaded its file to another machine")
        assertEquals(null, s.state.value.project)
        assertEquals("waiting.txt", s.composer.state.value.thread.attachments.single().name)
        val project = ProjectRef("env2", "p")
        after.onMain { s.dispatch(NewThreadAction.PickProject(project)) }
        after.settle()
        assertTrue(other.jobs.isEmpty(), "a link that names a project moved the draft's file")
        assertEquals(null, s.state.value.project)
        assertFalse(after.onMain { s.settle() })
        after.onMain { s.dispatch(NewThreadAction.NoProject) }
        assertEquals(null, scratch, "a scratch project would be made on an unrelated machine")
        after.onMain { s.dispatch(NewThreadAction.PickProject(project, moveFiles = true)) }
        after.until("explicitly moved") { other.jobs.size == 1 }
        after.onMain { s.dispatch(NewThreadAction.NoProject) }
        assertEquals("env2", scratch)
    }

    @Test
    fun `the files of a new thread go to the machine the user picks for it`() {
        val (rig, other) = two()
        val s = source(rig)
        val here = s.state.value.project!!.environmentId
        val (mine, theirs) = if (here == "env") uploads to other else other to uploads
        rig.pickNew("a.txt")
        rig.until("upload") { mine.jobs.size == 1 }
        rig.onSync { mine.jobs[0].done(Uploaded.Done("id-of-first")) }
        rig.until("up") { s.composer.state.value.thread.attachments.singleOrNull()?.remoteId == "id-of-first" }
        assertTrue(rig.onMain { s.settle() })
        // Its machine goes; nothing was settled when the project was chosen anew.
        val there = if (here == "env") "env2" else "env"
        rig.onMain { s.dispatch(NewThreadAction.PickProject(ProjectRef(there, "p"), moveFiles = true)) }
        rig.until("it goes up there") { theirs.jobs.size == 1 }
        assertEquals(null, s.composer.state.value.thread.attachments.single().remoteId)
        assertTrue(rig.onMain { s.settle() }, "the message may go and wait for it")
        rig.until("the first is told") { mine.released.toList() == listOf("id-of-first") }
        rig.onSync { theirs.jobs[0].done(Uploaded.Done("id-of-second")) }
        rig.until("up there") { s.composer.state.value.thread.attachments.single().remoteId == "id-of-second" }
        val files = s.composer.state.value.thread.attachments
        rig.onMain { s.launch(OutgoingMessage("m-new", Draft("words"), files)) }
        rig.until("stored") { outbox.rows.values.any { it.command.messageId == "m-new" } }
        val payload = outbox.rows.values.single { it.command.messageId == "m-new" }.command.payload
        assertTrue("id-of-second" in payload && "id-of-first" !in payload, payload)
    }

    @Test
    fun `an upload that was under way to another machine counts for nothing`() {
        val (rig, other) = two()
        val s = source(rig)
        val here = s.state.value.project!!.environmentId
        val (mine, theirs) = if (here == "env") uploads to other else other to uploads
        rig.pickNew("a.txt")
        rig.until("upload") { mine.jobs.size == 1 }
        rig.onMain { s.dispatch(NewThreadAction.PickProject(ProjectRef(if (here == "env") "env2" else "env", "p"), moveFiles = true)) }
        rig.until("there") { theirs.jobs.size == 1 && mine.jobs[0].isCancelled }
        mine.jobs[0].done(Uploaded.Done("id-of-first"))
        rig.until("released") { mine.released.toList() == listOf("id-of-first") }
        assertEquals(null, s.composer.state.value.thread.attachments.single().remoteId)
        // A message with a stale name leaves the file where it is.
        val taken = rig.onMain { rig.backend.attachments.take(Drafts.NEW, "m-1", s.composer.state.value.thread.attachments.map { it.copy(remoteId = "id-of-first") }, if (here == "env") "env2" else "env") }
        assertTrue(taken.isEmpty())
        assertEquals(1, s.composer.state.value.thread.attachments.size)
    }

    @Test
    fun `a new thread that was opened before any project was known uploads when one is`() {
        val rig = rig().bring()
        rig.until("ready") { rig.machine.isOnline && rig.played.shellSink != null }
        val s = source(rig)
        rig.pickNew("a.txt")
        rig.until("shown") { s.composer.state.value.thread.attachments.size == 1 }
        rig.settle()
        assertTrue(uploads.jobs.isEmpty())
        rig.played.shell(PlayedMachine.snapshot(PlayedMachine.row("t")), PlayedMachine.SYNCED)
        rig.until("upload") { uploads.jobs.size == 1 }
    }

    @Test
    fun `the uploads of one thread make way for those of another, and a late failure does not stick`() {
        val rig = rig().live(PlayedMachine.row("t"), PlayedMachine.row("u"))
        val c = composer(rig)
        val u = rig.onMain { LiveComposer(rig.backend, ThreadKey("env", "u")) }
        rig.pick("a.txt", "b.txt", "c.txt")
        rig.until("three") { uploads.jobs.size == 3 }
        rig.onMain { rig.backend.attachments.add(Drafts.key("env", "u"), listOf({ Picked("u.txt", "text/plain") { "u".byteInputStream() } })) }
        rig.until("waits") { u.state.value.thread.attachments.size == 1 }
        rig.settle()
        assertEquals(3, uploads.jobs.size)
        done(rig, 0, "up-0")
        rig.until("its turn") { uploads.jobs.size == 4 && uploads.jobs[3].upload.name == "u.txt" }
        // The line is back before the old upload has failed.
        rig.played.lose(comesBack = true)
        rig.until("away") { rig.machine.isOnline.not() || rig.played.asked > 1 }
        rig.until("back") { rig.machine.isOnline }
        rig.settle()
        rig.onSync { uploads.jobs[1].done(Uploaded.Failed) }
        rig.until("again") { uploads.jobs.size == 5 && uploads.jobs[4].upload.name == uploads.jobs[1].upload.name }
        assertTrue(c.state.value.thread.attachments.none { it.problem != null })
    }

    @Test
    fun `what the machine has thrown away by now goes up anew`() {
        var now = 1_000_000_000_000L
        val rig = rig().live(PlayedMachine.row("t"))
        val desk = AttachDesk(AttachPorts(File(directory.toFile(), "own"), { work -> work(); true }, rig.backend::on, {}, ::asIs, { now }))
        desk.target(draft, "env")
        desk.add(draft, listOf({ Picked("a.txt", "text/plain") { "a".byteInputStream() } }))
        rig.until("upload") { uploads.jobs.size == 1 }
        done(rig, 0, "up-1")
        assertEquals("up-1", desk[draft].single().remoteId)
        now += 21 * 3_600_000L
        assertEquals(null, desk[draft].single().remoteId)
        rig.until("anew") { uploads.jobs.size == 2 }
        done(rig, 1, "up-2")
        assertEquals("up-2", desk.take(draft, "m", desk[draft], "env").single().remoteId)
        // A refused message gives back the file and not the name.
        desk.hold("m")
        desk.stored("m")
        desk.keep("m")
        desk.give("m", draft, "env", listOf(dev.terncode.feature.composer.model.Attachment("up-2", AttachmentKind.File, "a.txt", remoteId = "up-2")), isRefused = true)
        assertEquals(null, desk[draft].single().remoteId)
        rig.until("once more") { uploads.jobs.size == 3 }
    }

    @Test
    fun `Cancel before or just after the recording is copied never delivers it to the composer`() = runBlocking {
        val work = ArrayList<() -> Unit>()
        val notices = ArrayList<String>()
        val desk = AttachDesk(AttachPorts(directory.resolve("attached").toFile(), { work.add(it) }, { _, missing, _ -> missing() }, { notices += it }, ::asIs))
        for (copied in listOf(false, true)) {
            val sound = directory.resolve("voice.wav").toFile().apply { writeText("sound") }
            val transfer = launch(start = CoroutineStart.UNDISPATCHED) {
                VoiceDesk.takeSound(desk, draft, sound, sound.name, "audio/wav")
                error("a cancelled recording was delivered")
            }
            assertTrue(work.isNotEmpty())
            if (copied) {
                work.removeAt(0)()
                assertEquals(1, desk[draft].size)
            }
            transfer.cancelAndJoin()
            sound.delete()
            while (work.isNotEmpty()) work.removeAt(0)()
            assertTrue(desk[draft].isEmpty())
            assertTrue(files().isEmpty())
            assertTrue(notices.isEmpty())
        }
    }

    @Test
    fun `a recording that cannot be sent is still in the draft, once, and one that is not taken stays with whoever recorded it`() {
        outbox.isFull = true
        val rig = rig().live(PlayedMachine.row("t"))
        val c = composer(rig)
        val sound = File(directory.toFile(), "voice.wav").apply { writeText("sound") }
        fun record() = runBlocking {
            withTimeout(10_000) { VoiceDesk.takeSound(rig.backend.attachments, draft, sound, "recording-1734300000000.wav", "audio/wav") }
        }
        val id = record()
        rig.until("up") { uploads.jobs.size == 1 }
        assertEquals("sound", uploads.jobs.single().bytes)
        rig.until("in the draft") { c.state.value.thread.attachments.size == 1 }
        assertEquals(c.state.value.thread.attachments.single().id, id, "only now the recording may go")
        done(rig, 0, "up-1")
        rig.until("known") { c.state.value.thread.attachments.single().remoteId == "up-1" }
        send(rig, c)
        rig.until("not sent") { c.state.value.outgoing.singleOrNull()?.state == dev.terncode.feature.composer.model.SendState.NotSent }
        assertTrue(c.state.value.thread.attachments.isEmpty(), "not in the message and the draft at once")
        rig.settle()
        assertEquals(1, files().size)
        rig.onMain { c.dispatch(ComposerAction.TakeBack("m-1")) }
        rig.until("back") { c.state.value.thread.attachments.singleOrNull()?.name == "recording-1734300000000.wav" }
        assertTrue(rig.played.sent.isEmpty())
        sound.writeText("")
        assertEquals(null, record())
    }

    @Test
    fun `an endless file is not read to its end`() {
        val rig = rig().live(PlayedMachine.row("t"))
        var given = 0L
        val endless = object : java.io.InputStream() {
            override fun read(): Int = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { given += it }
        }
        rig.onMain { rig.backend.attachments.add(draft, listOf({ Picked("endless.bin", "x/y") { endless } })) }
        rig.until("said", 30_000) { rig.notices.any { it == "endless.bin is larger than 50 MB" } }
        assertTrue(given < 60L shl 20)
        assertTrue(files().isEmpty())
    }

    @Test
    fun `an outbox that is full gives everything back`() {
        val rig = rig().live(PlayedMachine.row("t"))
        val c = composer(rig)
        rig.pick("a.txt")
        rig.until("upload") { uploads.jobs.size == 1 }
        done(rig, 0, "up-1")
        rig.until("up") { c.state.value.thread.attachments.singleOrNull()?.remoteId != null }
        outbox.isFull = true
        send(rig, c)
        rig.until("not sent") { c.state.value.outgoing.singleOrNull()?.state == dev.terncode.feature.composer.model.SendState.NotSent }
        rig.settle()
        assertEquals(1, files().size)
        rig.onMain { c.dispatch(ComposerAction.TakeBack("m-1")) }
        rig.until("back in the field") { c.state.value.thread.attachments.singleOrNull()?.remoteId == "up-1" && c.state.value.thread.given?.draft?.text == "words" }
        outbox.isFull = false
        send(rig, c, "m-2")
        rig.until("sent") { rig.played.sent.size == 1 }
        assertTrue("up-1" in rig.played.sent.single().command.payload)
        rig.settle()
        assertEquals(1, files().size)
    }

    @Test
    fun `a message sent before its file is up goes out by itself when it is, also in the next process`() {
        val first = rig().live(PlayedMachine.row("t"))
        val c = composer(first)
        first.pick("a.txt", "b.txt")
        first.until("uploads") { uploads.jobs.size == 2 }
        val a = uploads.jobs.first { it.upload.name == "a.txt" }
        first.onSync { a.done(Uploaded.Done("up-a")) }
        first.until("one is up") { c.state.value.thread.attachments.any { it.remoteId == "up-a" } }
        send(first, c)
        first.until("stored") { outbox.rows.isNotEmpty() }
        assertTrue(c.state.value.thread.attachments.isEmpty())
        assertEquals("Uploading 2 files, 75%", c.state.value.outgoing.single().note)
        first.settle()
        assertTrue(first.played.sent.isEmpty())
        first.close()
        rigs.clear()

        val second = rig().live(PlayedMachine.row("t"))
        second.until("goes on") { uploads.jobs.size == 3 }
        assertEquals("b.txt", uploads.jobs[2].upload.name)
        assertTrue(second.played.sent.isEmpty())
        // The line loses it: nobody has to do anything.
        second.onSync { uploads.jobs[2].done(Uploaded.Failed) }
        second.until("again by itself") { uploads.jobs.size == 4 }
        second.onSync { uploads.jobs[3].done(Uploaded.Done("up-b")) }
        second.until("sent") { second.played.sent.size == 1 }
        val payload = second.played.sent.single().command.payload
        assertTrue("\"id\":\"up-a\"" in payload && "\"id\":\"up-b\"" in payload && "local-" !in payload, payload)
    }

    @Test
    fun `a message whose file the machine refuses is back in the field with its words`() {
        val rig = rig().live(PlayedMachine.row("t"))
        val c = composer(rig)
        rig.pick("a.txt")
        rig.until("upload") { uploads.jobs.size == 1 }
        send(rig, c)
        rig.until("stored") { outbox.rows.isNotEmpty() }
        rig.onSync { uploads.jobs[0].done(Uploaded.Refused("Not accepted")) }
        rig.until("back") { c.state.value.thread.given?.draft?.text == "words" && c.state.value.thread.attachments.singleOrNull()?.name == "a.txt" }
        rig.until("not kept") { outbox.rows.isEmpty() }
        assertTrue(rig.played.sent.isEmpty())
        assertEquals(1, files().size)
    }

    @Test
    fun `what fails is tried again by itself, what is refused is not, and what is removed is released`() {
        val rig = rig().live(PlayedMachine.row("t"))
        val c = composer(rig)
        fun of(name: String) = c.state.value.thread.attachments.first { it.name == name }
        rig.pick("a.txt", "b.txt", "c.txt", "d.txt")
        rig.until("three at once") { uploads.jobs.size == 3 }
        rig.settle()
        assertEquals(3, uploads.jobs.size)
        val (one, two, three) = uploads.jobs.toList()
        rig.onSync { one.done(Uploaded.Failed); two.done(Uploaded.Refused("Not accepted")); three.done(Uploaded.Done("up-3")) }
        rig.until("the fourth") { uploads.jobs.size == 4 }
        rig.until("said") { of(one.upload.name).let { it.problem == null && it.remoteId == null } && of(two.upload.name).problem == "Not accepted" }
        rig.onMain { c.dispatch(ComposerAction.RemoveAttachment(of(three.upload.name).id)) }
        rig.until("released") { uploads.released.toList() == listOf("up-3") }
        val fourth = uploads.jobs[3]
        rig.onMain { c.dispatch(ComposerAction.RemoveAttachment(of(fourth.upload.name).id)) }
        rig.until("let go") { fourth.isCancelled }
        rig.until("again") { uploads.jobs.size == 5 }
        assertEquals(one.upload.name, uploads.jobs[4].upload.name)
        done(rig, 4, "up-1")
        rig.onMain { c.dispatch(ComposerAction.RetryAttachment(of(two.upload.name).id)) }
        rig.until("the user's own try") { uploads.jobs.size == 6 }
        rig.until("two files") { files().size == 2 }
    }

    @Test
    fun `empty, too large and unreadable files are said and not kept`() {
        val rig = rig().live(PlayedMachine.row("t"))
        rig.onMain {
            rig.backend.attachments.add(draft, listOf({ Picked("empty.txt", "text/plain") { "".byteInputStream() } }, { Picked("gone.txt", "text/plain") { throw java.io.FileNotFoundException("/secret/path") } }, { error("no name") }))
        }
        rig.until("said") { rig.notices.size == 3 }
        assertEquals(setOf("empty.txt is empty", "gone.txt could not be read", "That could not be read"), rig.notices.toSet())
        assertTrue(files().isEmpty())
        assertTrue(uploads.jobs.isEmpty())
    }

    @Test
    fun `a picture is asked of the machine once, kept on the phone, and gone with the machine`() {
        val rig = rig().live(PlayedMachine.row("t"))
        val decoded = CopyOnWriteArrayList<String>()
        fun desk() = PictureDesk(PicturePorts(File(directory.toFile(), "pics"), rig.backend::on) { file, side -> decoded += "${file.readText()} $side"; null })
        val mark = dev.terncode.feature.thread.view.AttachmentMark("id/../1", "a.png", true)
        kotlinx.coroutines.runBlocking {
            uploads.gives = null
            desk().of("env").load(mark, 10)
            assertTrue(decoded.isEmpty())
            uploads.gives = "bytes"
            // Its file stays, as a picture's does: what is no picture goes at once, and who asks after that asks the machine.
            val all = PictureDesk(PicturePorts(File(directory.toFile(), "many"), rig.backend::on) { _, _ -> throw OutOfMemoryError() }).of("env")
            kotlinx.coroutines.coroutineScope { repeat(5) { launch { all.load(mark, 20) } } }
            assertEquals(2, uploads.downloads.size)
            desk().of("env").load(mark, 30)
            desk().of("env").load(mark, 30)
            assertEquals(listOf("bytes 30", "bytes 30"), decoded.toList())
            assertEquals(4, uploads.downloads.size, "what is no picture is asked for anew")
            uploads.gives = "good"
            fun good() = PictureDesk(PicturePorts(File(directory.toFile(), "good"), rig.backend::on) { _, _ -> throw OutOfMemoryError() })
            good().of("env").load(mark, 30)
            good().of("env").load(mark, 30)
            assertEquals(5, uploads.downloads.size, "it is on the phone")
            desk().forget("env")
            assertTrue(File(directory.toFile(), "pics").walk().none { it.isFile })
            desk().of("nobody").load(mark, 30)
            assertEquals(5, uploads.downloads.size)
        }
    }

    @Test
    fun `a picture that went up from the phone is shown from its own copy, and never fetched back`() {
        val rig = rig().live(PlayedMachine.row("t"))
        val c = composer(rig)
        rig.pick("a.png")
        rig.until("upload") { uploads.jobs.size == 1 }
        send(rig, c)
        val copies = File(directory.toFile(), "pictures")
        rig.until("kept") { copies.walk().any { it.isFile && !it.name.endsWith(".part") } }
        // What the machine calls it once it has the message, which nobody on the phone knows before.
        val shown = dev.terncode.feature.thread.view.AttachmentMark("thread-t-1", "a.png", true, dev.terncode.feature.thread.view.AttachmentMark.sentName("m-1", "a.png", 14))
        val decoded = CopyOnWriteArrayList<String>()
        kotlinx.coroutines.runBlocking { PictureDesk(PicturePorts(copies, rig.backend::on) { file, side -> decoded += "${file.readText()} $side"; null }).of("env").load(shown, 20) }
        assertEquals(listOf("bytes of a.png 20"), decoded.toList())
        // What did not come waits for the line until the message has gone up.
        suspend fun quiet() = kotlinx.coroutines.withTimeoutOrNull(200) { rig.backend.attachments.quiet("env") }
        assertEquals(null, kotlinx.coroutines.runBlocking { quiet() })
        done(rig, 0, "up-1")
        assertEquals(true, kotlinx.coroutines.runBlocking { quiet() })
        assertTrue(uploads.downloads.isEmpty())
    }

    @Test
    fun `names are plain, not empty and not too long`() {
        assertEquals("a b.txt", AttachNames.clean("../x/a b.txt", "text/plain"))
        assertEquals("picture.jpg", AttachNames.clean(" \n", "image/jpeg"))
        assertEquals("file.pdf", AttachNames.clean("", "application/pdf"))
        assertEquals("IMG_1.png", AttachNames.clean("IMG_1", "image/png"))
        assertEquals("ab.txt", AttachNames.clean("a‮b\u0000.txt", "text/plain"))
        val long = AttachNames.clean("x".repeat(400) + ".tar", "application/x-tar")
        assertEquals(255, long.length)
        assertTrue(long.endsWith("x.tar"))
        assertFalse('/' in AttachNames.clean("a/b\\c", "x"))
    }
}
