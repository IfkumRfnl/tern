package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.Told
import dev.terncode.calls.list
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.feature.account.PairingState
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.QuestionAnswer
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.review.ChangesState
import dev.terncode.feature.thread.view.StoredTail
import dev.terncode.feature.thread.view.TailStore
import dev.terncode.feature.thread.view.ThreadAction
import dev.terncode.feature.thread.view.ThreadView
import dev.terncode.feature.thread.view.ViewPhase
import dev.terncode.feature.thread.view.changesWords
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.Role
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.OlderCursor
import java.io.File
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.junit.jupiter.api.AfterEach
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The app's whole wiring, without a screen, against the isolated server (tools/sandbox, 127.0.0.1:4783): real network, real
 * store, the key in memory. Only with -Dtern.sandbox=true; the server must be running.
 */
@EnabledIfSystemProperty(named = "tern.sandbox", matches = "true")
class SandboxTest {
    @TempDir
    lateinit var directory: Path
    private val rigs = ArrayList<Rig>()

    private fun rig(name: String = "a") = Rig(File(directory.toFile(), name).apply { mkdirs() }).also { rigs += it }

    @AfterEach
    fun close() = rigs.forEach { runCatching { it.close() } }

    private fun code(slot: String = ""): String = sandbox("pair", slot).lines().last()

    /** Through a file, and without waiting for anything the command leaves behind. */
    private fun sandbox(command: String, slot: String = ""): String {
        val root = File(checkNotNull(System.getProperty("tern.root")))
        val out = File("build/sandbox-$command-${System.nanoTime()}.txt").absoluteFile.apply { parentFile?.mkdirs() }
        val script = File(root, "tools/sandbox/sandbox.ps1").path
        if (command == "start") return started(script, out)
        val process = ProcessBuilder("pwsh", "-NoProfile", "-File", script, command).redirectErrorStream(true).redirectOutput(out)
        process.environment().keys.removeIf { it.startsWith("T3CODE_") || it.startsWith("CLAUDE") }
        if (slot.isNotEmpty()) process.environment()["TERN_SANDBOX"] = slot
        val running = process.start()
        check(running.waitFor(90, TimeUnit.SECONDS) && running.exitValue() == 0) { "sandbox $command" }
        return out.readText().trim()
    }

    /** Not as a child: the server would inherit every handle of this process, and whoever waits for one of them to close waits for the server. */
    private fun started(script: String, out: File): String {
        val line = "cmd /d /c pwsh -NoProfile -File $script start > $out 2>&1"
        check(' ' !in script && ' ' !in out.path) { "a path with a space" }
        val quoted = line.replace("'", "''")
        val process = ProcessBuilder("pwsh", "-NoProfile", "-Command", "\$r = Invoke-CimMethod Win32_Process Create -Arguments @{ CommandLine = '$quoted' }; exit \$r.ReturnValue")
            .redirectErrorStream(true).redirectOutput(File(out.path + ".how"))
        process.environment().keys.removeIf { it.startsWith("T3CODE_") || it.startsWith("CLAUDE") }
        val running = process.start()
        check(running.waitFor(30, TimeUnit.SECONDS) && running.exitValue() == 0) { "sandbox start: ${File(out.path + ".how").readText()}" }
        val end = System.currentTimeMillis() + 90_000
        while (true) {
            val said = if (out.exists()) out.readText() else ""
            if ("pid " in said || "already running" in said) return said.trim()
            check(System.currentTimeMillis() < end && "Exception" !in said) { "sandbox start: $said" }
            Thread.sleep(200)
        }
    }

    private fun note(text: String) {
        println("TC_EVIDENCE $text")
        File("build/sandbox.txt").apply { parentFile?.mkdirs() }.appendText(text + "\n")
    }

    private fun paired(rig: Rig = rig()): Rig {
        rig.backend.load()
        rig.backend.start()
        pair(rig, code())
        rig.until("paired", 30_000) { rig.backend.desk.state.value is PairingState.Paired }
        rig.until("live", 30_000) { online(rig) && rig.rows().isNotEmpty() && rig.backend.inbox.state.value.environments.all { it.link.live } }
        return rig
    }

    /** As the screen does it: look, see where it goes, agree. */
    private fun pair(rig: Rig, code: String) {
        val desk = rig.backend.desk
        desk.reset()
        desk.look(code)
        rig.until("an answer to the look", 30_000) { desk.state.value.let { it is PairingState.Confirm || it is PairingState.Failed } }
        if (desk.state.value is PairingState.Failed) return
        val at = desk.state.value as PairingState.Confirm
        assertEquals("http://127.0.0.1:4783" to false, at.address to at.encrypted)
        assertEquals("Tern sandbox", at.machine)
        desk.confirm()
    }

    private fun online(rig: Rig) = rig.backend.inbox.state.value.environments.any { it.link.online }

    private object NoTails : TailStore {
        override fun read() = null
        override fun write(tail: StoredTail) = Unit
    }

    private class Open(val rig: Rig, val key: ThreadKey) : AutoCloseable {
        val composer = rig.onMain { LiveComposer(rig.backend, key) }
        val thread = rig.onMain { LiveThread(rig.backend, key, NoTails, isNew = true) }

        @Volatile
        var view: ThreadView? = null
        private val watch = thread.watch { v, _ -> view = v }
        fun users(text: String) = view?.rows.orEmpty().count { (it.item as? UserMessageItem)?.text?.contains(text) == true }
        fun idle() = view?.let { v -> v.phase == ViewPhase.Live && v.runs.isNotEmpty() && activeRun(v.runs) == null } == true
        fun send(text: String): String = UUID.randomUUID().toString().also { id -> rig.onMain { composer.dispatch(ComposerAction.Send(OutgoingMessage(id, Draft(text)))) } }

        override fun close() {
            watch.close()
            rig.onMain { thread.close(); composer.close() }
        }
    }

    private fun launch(rig: Rig, text: String): Open {
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("models") { source.composer.state.value.models.catalog.models.isNotEmpty() && source.state.value.projects.isNotEmpty() }
        val project = source.state.value.projects.first { it.name == "reef" }
        rig.onMain { source.dispatch(NewThreadAction.PickProject(ProjectRef(project.ref.environmentId, project.ref.projectId))) }
        rig.onMain { source.composer.dispatch(ComposerAction.SetRun(source.composer.state.value.run.copy(access = Access.Ask), emptyList())) }
        val from = System.nanoTime()
        val ref = rig.onMain { source.launch(OutgoingMessage(UUID.randomUUID().toString(), Draft(text))) }
        val open = Open(rig, ThreadKey(ref.environmentId, ref.threadId))
        assertEquals(1, open.composer.state.value.outgoing.size, "the bubble is there with the tap")
        rig.until("the first message is in the thread", 30_000) { open.users(text.take(20)) == 1 }
        note("new thread: tap to the message in the thread %d ms".format((System.nanoTime() - from) / 1_000_000))
        return open
    }

    @Test
    fun `a file and a picture go with a message, and the machine has them`() {
        val rig = paired()
        val open = launch(rig, "Attach ${UUID.randomUUID()} [tern:stream bytes=100 delay=5]")
        rig.until("idle", 30_000) { open.idle() }
        val draft = Drafts.key(open.key.environmentId, open.key.threadId)
        val dot = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==")
        rig.onMain {
            rig.backend.attachments.add(draft, listOf({ Picked("log.txt", "text/plain") { "a line\n".repeat(200_000).byteInputStream() } }, { Picked("dot.png", "image/png") { dot.inputStream() } }))
        }
        rig.until("uploaded; ${rig.notices}", 30_000) { open.composer.state.value.thread.attachments.let { all -> all.size == 2 && all.all { it.remoteId != null } } }
        val files = open.composer.state.value.thread.attachments
        val text = "With files ${UUID.randomUUID()} [tern:stream bytes=100 delay=5]"
        rig.onMain { open.composer.dispatch(ComposerAction.Send(OutgoingMessage(UUID.randomUUID().toString(), Draft(text), files))) }
        rig.until("in the thread", 30_000) { open.users(text.take(20)) == 1 }
        val message = open.view!!.rows.mapNotNull { it.item as? UserMessageItem }.single { text.take(20) in it.text.orEmpty() }
        assertEquals(setOf("log.txt" to 1_400_000L, "dot.png" to dot.size.toLong()), message.attachments.map { it.name to it.sizeBytes }.toSet())
        assertEquals(setOf("file", "image"), message.attachments.map { it.type }.toSet())
        rig.until("confirmed", 30_000) { open.composer.state.value.outgoing.isEmpty() }
        assertTrue(open.composer.state.value.thread.attachments.isEmpty())
        // And back, as it was.
        var got: ByteArray? = null
        val desk = PictureDesk(PicturePorts(File(directory.toFile(), "pics"), rig.backend::on) { file, _ -> got = file.readBytes(); null })
        val picture = message.attachments.single { it.name == "dot.png" }
        kotlinx.coroutines.runBlocking { desk.of(open.key.environmentId).load(dev.terncode.feature.thread.view.AttachmentMark(picture.id, "dot.png", true), 64) }
        assertTrue(dot.contentEquals(got))
        // One that is removed again is released; asking for it once more changes nothing.
        rig.onMain { rig.backend.attachments.add(draft, listOf({ Picked("other.txt", "text/plain") { "x".byteInputStream() } })) }
        rig.until("up", 30_000) { open.composer.state.value.thread.attachments.singleOrNull()?.remoteId != null }
        rig.onMain { open.composer.dispatch(ComposerAction.RemoveAttachment(open.composer.state.value.thread.attachments.single().id)) }
        assertTrue(open.composer.state.value.thread.attachments.isEmpty())
        open.close()
    }

    @Test
    fun `pair, read, close, and the next first frame is there from the cache`() {
        val first = paired()
        val rows = first.rows()
        assertTrue(rows.any { it.project.name == "reef" })
        assertTrue(first.backend.catalog(first.backend.inbox.state.value.environments.single().id).catalog.models.any { it.key.model == "tern-fast" })
        first.close()
        rigs.clear()
        val files = File(directory.toFile(), "a").walk().filter { it.isFile }.toList()
        val second = rig()
        val from = System.nanoTime()
        second.backend.load()
        val took = (System.nanoTime() - from) / 1_000
        val shown = second.rows()
        assertEquals(listOf("cache"), second.touched.distinct())
        assertEquals(rows.filter { it.bucket < Bucket.Snoozed }.map { it.key }.take(40).toSet(), shown.filter { it.bucket < Bucket.Snoozed }.map { it.key }.take(40).toSet())
        assertTrue(shown.all { it.project.name.isNotEmpty() }, "every row knows its project: ${shown.filter { it.project.name.isEmpty() }}")
        second.backend.start()
        second.until("live again", 30_000) { online(second) && second.backend.inbox.state.value.environments.all { it.link.live } }
        note("first frame: ${shown.size} rows loaded in $took us on the PC; ${files.size} files")
        assertEquals(emptyList<String>(), second.problems.toList())
    }

    /** The server's cut is days old and the sandbox is not: read from the future, its settled threads are older ones. */
    @Test
    fun `pages of settled threads`() {
        val rig = paired()
        val env = rig.backend.inbox.state.value.environments.single().id
        fun page(from: OlderCursor) = java.util.concurrent.CompletableFuture<List<ShellThread>?>().also { f ->
            rig.backend.on(env, { f.complete(null) }) { m -> m.olderSettled(from, 3) { f.complete(it) } }
        }.get(20, TimeUnit.SECONDS)
        val first = checkNotNull(page(OlderCursor("2030-01-01T00:00:00.000Z", null)))
        assertEquals(3, first.size)
        assertEquals(first.map { it.settledAt }, first.map { it.settledAt }.sortedByDescending { it })
        val second = checkNotNull(page(OlderCursor(first.last().settledAt!!, first.last().id)))
        assertTrue(second.isNotEmpty() && second.none { s -> first.any { it.id == s.id } })
        note("settled: ${first.size} + ${second.size}")
    }

    @Test
    fun `what a thread has changed`() {
        val rig = paired()
        val tag = UUID.randomUUID().toString().take(8)
        // Other words each time: the folder is the same for every thread.
        val open = launch(rig, "Edit $tag [tern:edit seed=${System.nanoTime() % 1_000_000}]")
        rig.until("the run is over", 60_000) { open.idle() }
        val changes = rig.onMain { LiveChanges(rig.backend, open.key).also { it.load() } }
        // T3 has the checkpoint of a turn a moment after the turn.
        rig.until("changes", 40_000) { (changes.state.value as? ChangesState.Here)?.patch?.isEmpty == false }
        val patch = (changes.state.value as ChangesState.Here).patch
        assertTrue(patch.files.isNotEmpty() && patch.added > 0, "files ${patch.files.map { it.path }}")
        note("changes: ${patch.files.size} files, +${patch.added} -${patch.removed}")
        // The way there: the row of the Workspace sheet.
        rig.until("the thread says so") { open.thread.frame.value.workspace.turns > 0 }
        assertEquals("Last turn: ${patch.files.size} files", open.thread.frame.value.workspace.changesWords())
        // A machine that is gone: what is there stays, and a new screen says so.
        rig.backend.close()
        rig.onMain { changes.load() }
        assertTrue(changes.state.value is ChangesState.Here)
        changes.close()
    }

    @Test
    fun `a Keystore that fails is an unreachable machine, or a failed pairing, and never the end of the process`() {
        val rig = rig()
        rig.backend.load()
        rig.backend.start()
        rig.hasBrokenKeys = true
        val code = code()
        pair(rig, code)
        rig.until("an answer", 30_000) { rig.backend.desk.state.value.let { it is PairingState.Failed && it.keys } }
        rig.hasBrokenKeys = false
        // The keys are asked for before the code is spent: it is as good as before.
        pair(rig, code)
        rig.until("paired", 30_000) { rig.backend.desk.state.value is PairingState.Paired }
        rig.until("live", 30_000) { online(rig) }
    }

    @Test
    fun `a wrong code is refused, and so is one that was used`() {
        val rig = rig()
        rig.backend.load()
        rig.backend.start()
        val once = code()
        for (bad in listOf("0000-0000", once, once)) {
            pair(rig, bad)
            rig.until("an answer", 30_000) { rig.backend.desk.state.value.let { it is PairingState.Paired || it is PairingState.Failed } }
            if (bad != once) assertTrue(rig.backend.desk.state.value is PairingState.Failed)
        }
        assertTrue(rig.backend.desk.state.value is PairingState.Failed, "the second time")
        assertFalse(rig.backend.desk.state.value.toString().contains(once))
        note("a used code: ${rig.backend.desk.state.value}")
    }

    @Test
    fun `a new thread, a stream, an approval from the inbox, a question, and what the server holds`() {
        val rig = paired()
        val tag = UUID.randomUUID().toString().take(8)
        val open = launch(rig, "Journey $tag go on. [tern:stream bytes=2500 delay=20]")
        rig.until("the run is over", 60_000) { open.idle() }
        assertTrue(open.view!!.rows.any { (it.item as? AssistantMessageItem)?.text?.length ?: 0 > 1_000 })
        rig.until("nothing waits") { open.composer.state.value.outgoing.isEmpty() }

        // An approval, answered from the row of the inbox after its text came.
        open.send("Ask $tag. [tern:approval]")
        open.close()
        rig.until("the row asks, with the whole command", 60_000) { rig.backend.inbox.row(open.key)?.request?.let { it.kind == RequestKind.Command && it.command == "harbour publish --dry-run" } == true }
        assertEquals(Bucket.NeedsYou, rig.backend.inbox.row(open.key)!!.bucket)
        rig.backend.inbox.dispatch(InboxAction.Allow(open.key, rig.backend.inbox.row(open.key)!!.request!!, 1))
        rig.until("allowed", 60_000) { rig.backend.inbox.row(open.key)?.let { it.request == null && it.bucket != Bucket.Working } == true }

        // A question, answered on its card.
        val again = Open(rig, open.key)
        rig.until("live", 30_000) { again.idle() }
        again.send("Question $tag. [tern:question]")
        rig.until("asked", 60_000) { again.composer.state.value.request is QuestionsRequest }
        val q = again.composer.state.value.request as QuestionsRequest
        rig.onMain { again.composer.dispatch(ComposerAction.Answer(q, RequestAnswer.Answers(mapOf(q.questions.single().id to QuestionAnswer.One("South"))))) }
        rig.until("answered", 60_000) { again.idle() && again.composer.state.value.request == null }

        // Another approval, denied on its card, with the reason.
        again.send("Deny $tag. [tern:approval]")
        // T3 sends the request first and what it asks for a moment later.
        rig.until("asked", 60_000) { (again.composer.state.value.request as? ApprovalRequest)?.text?.isNotEmpty() == true }
        val a = again.composer.state.value.request as ApprovalRequest
        rig.onMain { again.composer.dispatch(ComposerAction.Answer(a, RequestAnswer.Decided(Decision.Decline))) }
        rig.until("denied", 60_000) { again.idle() && again.composer.state.value.request == null }
        for (what in listOf("Journey $tag", "Ask $tag", "Question $tag", "Deny $tag")) assertEquals(1, again.users(what), "$what is in the thread once")
        rig.until("nothing is left to send") { rig.backend.inbox.row(again.key) != null && again.composer.state.value.outgoing.isEmpty() }
        val decisions = again.view!!.requests.mapNotNull { it.decision }
        assertEquals(listOf("accept", "decline"), decisions)
        note("journey $tag in ${again.key.threadId}: 4 messages once each, decisions $decisions")
        again.close()
        assertEquals(emptyList<String>(), rig.problems.toList())
    }

    @Test
    fun `stop, settle, undo`() {
        val rig = paired()
        val open = launch(rig, "Long ${UUID.randomUUID()} [tern:stream bytes=60000 delay=200]")
        rig.until("runs", 30_000) { open.view?.let { activeRun(it.runs) } != null }
        rig.onMain {
            open.thread.dispatch(ThreadAction.Stop)
            assertEquals("Stopping…", open.thread.frame.value.dock.stop?.text)
            open.thread.dispatch(ThreadAction.Stop)
        }
        rig.until("stopped", 30_000) { open.idle() && open.thread.frame.value.dock.stop == null }
        assertEquals(emptyList<String>(), rig.notices.toList())
        val settle = InboxAction.Settle(open.key)
        rig.backend.inbox.dispatch(settle)
        rig.until("settled at once") { rig.backend.inbox.row(open.key)?.bucket == Bucket.Settled }
        Thread.sleep(3_000)
        assertEquals(Bucket.Settled, rig.backend.inbox.row(open.key)?.bucket, "and it is the machine's word now")
        rig.backend.inbox.dispatch(InboxAction.Undo(settle))
        rig.until("back") { rig.backend.inbox.row(open.key)?.bucket == Bucket.Recent }
        open.close()
    }

    @Test
    fun `a message is taken back out of the machine's queue, with all of its words`() {
        val rig = paired()
        val tag = UUID.randomUUID().toString().take(8)
        val open = launch(rig, "Queue $tag [tern:stream bytes=60000 delay=200]")
        rig.until("runs", 30_000) { open.view?.let { activeRun(it.runs) } != null }
        val text = listOf("Later $tag", "", "and more").joinToString(System.lineSeparator().takeLast(1))
        val id = UUID.randomUUID().toString()
        rig.onMain { open.composer.dispatch(ComposerAction.Send(OutgoingMessage(id, Draft(text), mode = dev.terncode.feature.composer.model.SendMode.Queue))) }
        rig.until("queued", 30_000) { open.view!!.runs.any { it.userMessageId == id && it.status == dev.terncode.protocol.model.RunStatus.Queued } && open.composer.state.value.outgoing.isEmpty() }
        rig.onMain {
            open.thread.dispatch(ThreadAction.EditQueued(dev.terncode.feature.thread.view.Queued(id, "one line")))
            assertTrue(open.thread.frame.value.dock.queue[id] != null)
        }
        rig.until("back", 30_000) { open.composer.state.value.thread.given != null }
        assertEquals(text, open.composer.state.value.thread.given!!.draft.text)
        rig.until("the machine has let go", 30_000) { open.view!!.runs.first { it.userMessageId == id }.status == dev.terncode.protocol.model.RunStatus.Cancelled }
        // Once more: it is not in the queue any more.
        rig.onMain { open.thread.dispatch(ThreadAction.EditQueued(dev.terncode.feature.thread.view.Queued(id, "one line"))) }
        rig.until("said") { "That message has started" in rig.notices }
        rig.onMain { open.thread.dispatch(ThreadAction.Stop) }
        rig.until("stopped", 30_000) { open.idle() }
        note("queue $tag: taken back as ${open.view!!.runs.first { it.userMessageId == id }.status}")
        open.close()
    }

    @Test
    fun `a code never goes to another machine than the one that was shown, and is as good as before`() {
        val rig = rig()
        rig.backend.load()
        rig.backend.start()
        val code = code()
        val found = rig.backend.desk.lookNow(code)
        val e = org.junit.jupiter.api.Assertions.assertThrows(dev.terncode.connect.ConnectFailure::class.java) { rig.backend.desk.pairNow(PairingDesk.Found(found.link, "another", found.label)) }
        assertEquals("other_machine", e.code)
        pair(rig, code)
        rig.until("paired", 30_000) { rig.backend.desk.state.value is PairingState.Paired }
        // Paired again while it runs: the same machine, one address.
        rig.until("live", 30_000) { online(rig) }
        pair(rig, code())
        rig.until("paired again", 30_000) { rig.backend.desk.state.value is PairingState.Paired }
        rig.until("live", 30_000) { online(rig) && rig.backend.inbox.state.value.environments.size == 1 }
    }

    @Test
    fun `a process that ends right after the tap has not lost the message, and it is sent once`() {
        val first = paired()
        val tag = UUID.randomUUID().toString().take(8)
        val open = launch(first, "Death $tag [tern:stream bytes=200 delay=5]")
        first.until("idle", 60_000) { open.idle() }
        open.send("After death $tag [tern:stream bytes=200 delay=5]")
        // Whatever of it has reached the disk or the wire by now.
        first.until("stored") { open.composer.state.value.outgoing.isNotEmpty() }
        Thread.sleep(30)
        first.close()
        rigs.clear()
        val second = rig()
        second.backend.load()
        second.backend.start()
        val again = Open(second, open.key)
        second.until("it is in the thread", 60_000) { again.users("After death $tag") == 1 && again.idle() && again.composer.state.value.outgoing.isEmpty() }
        assertEquals(1, again.users("After death $tag"))
        note("process death $tag: the message is in the thread once")
        again.close()
    }

    /** Stops and starts the isolated server, so only when nobody else uses it: -Dtern.sandbox.restart=true. */
    @Test
    @EnabledIfSystemProperty(named = "tern.sandbox.restart", matches = "true")
    fun `a server that is killed while messages go out, and comes back`() {
        val rig = paired()
        val tag = UUID.randomUUID().toString().take(8)
        val open = launch(rig, "Restart $tag [tern:stream bytes=100 delay=5]")
        rig.until("idle", 60_000) { open.idle() }
        val killer = Thread { sandbox("stop") }.apply { start() }
        repeat(KILLED) { n ->
            open.send("Kill $n. $tag [tern:stream bytes=100 delay=5]")
            Thread.sleep(150)
        }
        killer.join()
        rig.until("offline", 60_000) { !online(rig) }
        open.send("Offline $tag [tern:stream bytes=100 delay=5]")
        val before = open.composer.state.value.outgoing.map { it.state }
        assertTrue(rig.rows().isNotEmpty(), "the cached inbox stays")
        sandbox("start")
        rig.backend.foreground()
        rig.until("online", 90_000) { online(rig) }
        // One that was on the wire when the server died, and was overtaken by the next: looked up, not there, and said so.
        rig.until("the machine was asked", 60_000) { open.composer.state.value.outgoing.all { it.state == SendState.NotDelivered } }
        val lost = open.composer.state.value.outgoing.map { it.id }
        rig.onMain { lost.forEach { open.composer.dispatch(ComposerAction.Retry(it)) } }
        rig.until("everything is in the thread", 60_000) { open.composer.state.value.outgoing.isEmpty() }
        // Queued runs have no row yet; the records of the messages are what counts.
        fun records(text: String) = open.view!!.messages.count { it.role == Role.User && text in it.text }
        for (n in 0 until KILLED) assertEquals(1, records("Kill $n. $tag"), "Kill $n")
        assertEquals(1, records("Offline $tag"))
        note("server killed while sending, $tag: states meanwhile ${before.groupingBy { it }.eachCount()}; ${lost.size} not delivered and sent again by a tap, ${KILLED + 1} messages once each")
        open.close()
    }

    @Test
    fun `any question and any stream, and a star that reaches the machine's settings`() {
        val rig = paired()
        val id = rig.backend.inbox.state.value.environments.first().id
        val calls = rig.backend.calls(id)
        fun favorites() = runBlocking { calls.ask("server.getSettings") }.value.list("favorites").map { it.words("model") }
        val key = rig.backend.catalog(id).catalog.models.first().key
        rig.backend.choices.star(key, true)
        rig.until("starred there", 20_000) { key.model in favorites() }
        rig.until("told", 5_000) { rig.backend.choices.untold(id).isEmpty() }
        rig.backend.choices.star(key, false)
        rig.until("taken away there", 20_000) { key.model !in favorites() }
        runBlocking {
            val refused = calls.ask("projects.listEntries", buildJsonObject { put("cwd", "Z:/none") })
            assertTrue(refused is Answer.Refused, "$refused")
            val first = calls.follow("subscribeServerConfig").take(2).toList()
            assertTrue(first[0] is Told.Began && first[1] is Told.Value, "$first")
            note("calls: a question, a refusal (${(refused as Answer.Refused).tag}), a stream; a star written to the settings and taken back")
        }
    }

    @Test
    fun `files and threads for an at sign, and messages for the search`() {
        val rig = paired()
        val word = "quokka${System.currentTimeMillis() % 100000}"
        val open = launch(rig, "Look for $word please [tern:stream bytes=100 delay=5]")
        rig.until("idle", 60_000) { open.idle() }
        rig.onMain { open.composer.dispatch(ComposerAction.FindMentions("read")) }
        rig.until("files", 20_000) { open.composer.state.value.suggest.hits?.paths?.isNotEmpty() == true }
        val paths = open.composer.state.value.suggest.hits!!.paths.map { it.path }
        rig.until("found in messages", 30_000) {
            rig.backend.inbox.dispatch(InboxAction.SearchMessages(word))
            Thread.sleep(500)
            rig.backend.inbox.state.value.messageHits?.threads?.any { it.key == open.key && word in it.snippet } == true
        }
        note("mentions: ${paths.size} paths, message search found the new thread with its snippet")
        open.close()
    }

    @Test
    fun `fork, rename and roll back`() {
        val rig = paired()
        val tag = System.currentTimeMillis() % 100000
        val open = launch(rig, "First $tag [tern:stream bytes=100 delay=5]")
        rig.until("idle", 60_000) { open.idle() }
        open.send("Second $tag [tern:stream bytes=100 delay=5]")
        rig.until("second", 60_000) { open.users("Second $tag") == 1 && open.idle() && open.view!!.runs.size == 2 }
        val first = open.view!!.messages.first { it.role == Role.User && "First $tag" in it.text }
        val made = java.util.concurrent.CompletableFuture<ThreadKey>()
        open.thread.forked = { made.complete(it) }
        rig.onMain { open.thread.dispatch(ThreadAction.Fork(first.id)) }
        val fork = Open(rig, made.get(10, TimeUnit.SECONDS))
        rig.until("the fork is there", 60_000) { fork.view?.phase == ViewPhase.Live && fork.users("First $tag") == 1 }
        assertEquals(0, fork.users("Second $tag"))
        rig.onMain { open.thread.rename("Renamed $tag") }
        rig.until("renamed", 30_000) { open.thread.frame.value.title == "Renamed $tag" }
        val second = open.view!!.messages.first { it.role == Role.User && "Second $tag" in it.text }
        rig.onMain { open.thread.dispatch(ThreadAction.RollBack(second.id, files = true)) }
        rig.until("why not", 30_000) { rig.notices.any { "worktree" in it } }
        rig.onMain { open.thread.dispatch(ThreadAction.RollBack(second.id, files = false)) }
        rig.until("rolled back", 30_000) { open.users("Second $tag") == 0 }
        assertEquals(1, open.users("First $tag"))
        note("fork: the new thread has the first message only; renamed; roll back: second message there ${open.users("Second $tag")}, notices ${rig.notices}")
        fork.close()
        open.close()
    }

    @Test
    fun `a new thread in a worktree of its own`() {
        val rig = paired()
        val tag = System.currentTimeMillis() % 100000
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("models") { source.composer.state.value.models.catalog.models.isNotEmpty() && source.state.value.projects.isNotEmpty() }
        val project = source.state.value.projects.first { it.name == "reef" }
        rig.onMain { source.dispatch(NewThreadAction.PickProject(project.ref)) }
        rig.until("branches", 20_000) { source.state.value.branches.isNotEmpty() }
        rig.onMain { source.dispatch(NewThreadAction.SetWorktree(true)) }
        val state = source.state.value
        assertTrue(state.worktree && state.base.isNotEmpty(), "$state")
        val ref = rig.onMain { source.launch(OutgoingMessage(UUID.randomUUID().toString(), Draft("Tree $tag [tern:stream bytes=100 delay=5]"))) }
        val open = Open(rig, ThreadKey(ref.environmentId, ref.threadId))
        rig.until("it runs in its worktree", 90_000) { open.users("Tree $tag") == 1 && open.idle() }
        var path: String? = null
        rig.backend.on(ref.environmentId, {}) { m -> m.hub.watch(ref.threadId) { s, _ -> path = s.data?.thread?.worktreePath ?: path } }
        rig.until("a worktree", 20_000) { path != null }
        rig.until("no bubble of its own any more", 10_000) { open.composer.state.value.outgoing.isEmpty() }
        note("worktree: ${state.branches.size} branches, base ${state.base}, worktree made, notices ${rig.notices}")
        open.close()
    }

    @Test
    fun `the files of a project`() {
        val rig = paired()
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("projects") { source.state.value.projects.any { it.name == "reef" } }
        val project = source.state.value.projects.first { it.name == "reef" }
        val place = dev.terncode.feature.files.Place(project.ref.environmentId, rig.backend.projectPath(project.ref.environmentId, project.ref.projectId).orEmpty(), "")
        val model = rig.onMain { dev.terncode.feature.files.FilesModel(rig.backend.calls(place.environmentId), place, rig.mainContext) }
        rig.until("the tree", 20_000) { model.isLoaded }
        val top = rig.onMain { model.shown }
        assertTrue(top.isNotEmpty(), model.words)
        top.firstOrNull { it.folder && !it.ignored }?.let { f ->
            rig.onMain { model.toggle(f) }
            rig.until("a folder opens", 20_000) { rig.onMain { model.shown.size } > top.size }
        }
        rig.onMain { model.search("e", contents = true) }
        rig.until("contents found", 60_000) { !model.lines.isNullOrEmpty() }
        val hit = model.lines!!.first()
        val text = kotlinx.coroutines.runBlocking {
            rig.backend.calls(place.environmentId).ask("projects.readFile", kotlinx.serialization.json.buildJsonObject {
                put("cwd", kotlinx.serialization.json.JsonPrimitive(place.folder))
                put("relativePath", kotlinx.serialization.json.JsonPrimitive(hit.path))
            })
        }
        assertTrue(text is dev.terncode.calls.Answer.Given, "$text")
        val copy = kotlinx.coroutines.runBlocking { rig.backend.files.fetch(place.environmentId, place.resource(hit.path), hit.path.substringAfterLast('/'), again = true) }
        note("files: ${top.size} at the top, ${model.lines!!.size} lines found, one read, fetched ${copy?.length()} bytes")
        assertTrue(copy != null && copy.length() > 0)
    }

    @Test
    fun `commit, switch and make branches`() {
        val rig = paired()
        val source = rig.onMain { LiveNewThread(rig.backend) }
        rig.until("projects") { source.state.value.projects.any { it.name == "reef" } }
        val project = source.state.value.projects.first { it.name == "reef" }
        rig.onMain { source.dispatch(NewThreadAction.PickProject(project.ref)) }
        rig.until("branches", 20_000) { source.state.value.branches.isNotEmpty() }
        rig.onMain { source.dispatch(NewThreadAction.SetWorktree(true)) }
        val tag = System.currentTimeMillis() % 100000
        val ref = rig.onMain { source.launch(OutgoingMessage(UUID.randomUUID().toString(), Draft("Git $tag [tern:stream bytes=100 delay=5]"))) }
        var path: String? = null
        rig.until("in the list", 60_000) { rig.rows().any { it.key.threadId == ref.threadId } }
        rig.backend.on(ref.environmentId, {}) { m -> m.hub.watch(ref.threadId) { s, _ -> path = s.data?.thread?.worktreePath ?: path } }
        rig.until("a worktree", 60_000) { path != null }
        val folder = path!!
        val calls = rig.backend.calls(ref.environmentId)
        val said = java.util.Collections.synchronizedList(ArrayList<String>())
        val moves = java.util.Collections.synchronizedList(ArrayList<String>())
        val host = object : dev.terncode.feature.git.GitHost {
            override fun tell(words: String) { said += words }
            override suspend fun moved(branch: String, worktree: String?): String? {
                moves += branch
                return calls.order("thread.metadata.update", ref.threadId) {
                    put("branch", kotlinx.serialization.json.JsonPrimitive(branch))
                    put("worktreePath", kotlinx.serialization.json.JsonPrimitive(worktree))
                }
            }
        }
        kotlinx.coroutines.runBlocking {
            for (name in listOf("kept-$tag.txt", "left-$tag.txt")) calls.ask("projects.writeFile", kotlinx.serialization.json.buildJsonObject {
                put("cwd", kotlinx.serialization.json.JsonPrimitive(folder))
                put("relativePath", kotlinx.serialization.json.JsonPrimitive(name))
                put("contents", kotlinx.serialization.json.JsonPrimitive("one two"))
            })
        }
        val git = rig.onMain { dev.terncode.feature.git.GitModel(calls, folder, ref.threadId, folder, rig.backend.projectPath(ref.environmentId, project.ref.projectId).orEmpty(), host, rig.mainContext) }
        rig.until("both files are seen", 30_000) { git.status?.files?.size == 2 }
        rig.onMain { git.run(dev.terncode.feature.git.GitAction.Commit, "Keep $tag", newBranch = false, files = listOf("kept-$tag.txt")) }
        rig.until("committed: $said ${git.failed}", 60_000) { git.doing == null && git.status?.files?.size == 1 }
        assertEquals("", git.failed)
        rig.onMain { git.create("live $tag") }
        rig.until("on the new branch: $said ${git.failed}", 60_000) { git.doing == null && git.status?.branch == "feature/live-$tag" }
        assertEquals(listOf("feature/live-$tag"), moves.toList())
        rig.until("in the list of branches", 20_000) { git.branches?.any { it.name == "feature/live-$tag" && it.isCurrent } == true }
        val changes = LiveChanges(rig.backend, ThreadKey(ref.environmentId, ref.threadId))
        fun patch(part: ChangesPart): List<String> {
            changes.pick(part)
            rig.until("patch of ${part.title}", 30_000) { changes.state.value is dev.terncode.feature.review.ChangesState.Here }
            return (changes.state.value as dev.terncode.feature.review.ChangesState.Here).patch.files.map { it.path }
        }
        changes.load()
        assertEquals(listOf("left-$tag.txt"), patch(ChangesPart.Uncommitted))
        assertTrue("kept-$tag.txt" in patch(ChangesPart.Branch), "the branch")
        rig.until("turns", 20_000) { changes.turns.value.isNotEmpty() }
        val turn = patch(changes.turns.value.first())
        note("changes: uncommitted and branch by part; turns ${changes.turns.value}; the first has $turn")
        changes.close()
        note("git: ${git.status?.summary}; said $said; ${git.branches?.size} branches; push: ${git.status?.whyNoPush}")
        rig.onMain { git.close() }
    }

    @Test
    fun `add, change, clone and remove projects`() {
        val rig = paired()
        rig.until("the list", 20_000) { rig.backend.projectList.value.any { it.title == "reef" } }
        val reef = rig.backend.projectList.value.first { it.title == "reef" }
        val said = java.util.Collections.synchronizedList(ArrayList<String>())
        val model = rig.onMain { dev.terncode.feature.projects.Projects(rig.backend::allCalls, rig.backend.projectList, { said += it }, rig.mainContext) }
        val m = rig.backend.calls(reef.environmentId)
        val tag = System.currentTimeMillis() % 100000
        val folder = File(File(checkNotNull(System.getProperty("tern.root"))), "sandbox/projects").path
        val listing = kotlinx.coroutines.runBlocking { model.browse(m, folder) }
        assertTrue(listing.folders.any { it.first == "reef" }, listing.words)
        val missing = kotlinx.coroutines.runBlocking { model.browse(m, "$folder/none-$tag") }
        assertTrue(missing.missing && missing.words.isNotEmpty(), missing.words)
        // One that is there is opened, not added twice.
        var opened: String? = null
        rig.onMain { model.add(m, reef.folder) { opened = it.id } }
        assertEquals(reef.id, opened)
        var cloned: dev.terncode.feature.projects.Project? = null
        rig.onMain { model.clone(m, reef.folder, "$folder/copy-$tag") { cloned = it } }
        rig.until("cloned: ${model.trouble}", 60_000) { cloned != null && model.clones.none { it.phase == "running" } }
        val one = cloned!!
        fun now() = rig.backend.projectList.value.firstOrNull { it.id == one.id }
        rig.onMain {
            model.update(one) { put("title", kotlinx.serialization.json.JsonPrimitive("Copy $tag")) }
            model.setIcon(one, "\uD83D\uDC1A")
        }
        rig.until("renamed, with an icon: $said", 20_000) { now()?.title == "Copy $tag" && now()?.icon != null }
        val script = dev.terncode.feature.projects.Script("s1", "Dev", "echo hi", "play", false, false, false, "")
        rig.onMain { model.update(one) { put("scripts", kotlinx.serialization.json.JsonArray(listOf(script.encode(null)))) } }
        rig.until("a script: $said", 20_000) { now()?.scripts?.size == 1 }
        rig.onMain { model.update(one) { put("archived", kotlinx.serialization.json.JsonPrimitive(true)) } }
        rig.until("archived: $said", 20_000) { now()?.archived == true }
        var gone = false
        rig.onMain { model.remove(one) { gone = true } }
        rig.until("removed: ${model.trouble}", 30_000) { gone && now() == null }
        val hosts = kotlinx.coroutines.runBlocking { model.hosts(m) }
        note("projects: browsed ${listing.folders.size}, cloned to copy-$tag, renamed, icon, script, archived, removed; new ones in '${model.newRoot(m)}'; hosts ${hosts.map { it.kind }}; said $said")
        File(folder, "copy-$tag").deleteRecursively()
        rig.onMain { model.close() }
    }

    @Test
    fun `a shell in a terminal`() {
        val rig = paired()
        val row = rig.rows().first { it.project.name == "reef" }
        val folder = rig.backend.projectPath(row.key.environmentId, row.project.id).orEmpty()
        val said = java.util.Collections.synchronizedList(ArrayList<String>())
        val place = dev.terncode.feature.terminal.TerminalPlace(row.key.threadId, folder, "")
        val tag = System.currentTimeMillis() % 100000
        val model = rig.onMain { dev.terncode.feature.terminal.TerminalModel(rig.backend.calls(row.key.environmentId), place, "term-9", { said += it }, rig.mainContext) }
        rig.until("a session", 20_000) { model.session != null }
        val s = model.session!!
        rig.onMain { s.resizeForTest(60, 20) }
        rig.until("it runs: ${s.words} $said", 30_000) { s.phase == dev.terncode.feature.terminal.Phase.Running }
        Thread.sleep(1500)
        rig.onMain { s.write("echo one-$tag\r") }
        rig.until("the shell answers", 20_000) { s.textForTest().lines().any { it.trim() == "one-$tag" } }
        rig.onMain { s.resizeForTest(40, 12) }
        rig.onMain { s.write("echo two-$tag\r") }
        rig.until("also after a resize", 20_000) { s.textForTest().lines().any { it.trim() == "two-$tag" } }
        // Somebody else's view of it has the same history.
        val other = rig.onMain { dev.terncode.feature.terminal.TerminalModel(rig.backend.calls(row.key.environmentId), place, "", { said += it }, rig.mainContext) }
        rig.until("found by itself", 20_000) { other.session?.id == "term-9" }
        rig.onMain { other.session!!.resizeForTest(40, 12) }
        rig.until("its history", 20_000) { "one-$tag" in other.session!!.textForTest() && "two-$tag" in other.session!!.textForTest() }
        // A flood
        val t0 = System.currentTimeMillis()
        rig.onMain { s.write("for (\$i=0; \$i -lt 20000; \$i++) { \"line \$i of the flood\" }; echo done-$tag\r") }
        rig.until("the flood is through", 60_000) { s.textForTest().lines().any { it.trim() == "done-$tag" } }
        val took = System.currentTimeMillis() - t0
        var gone = false
        rig.onMain { model.close(s) { gone = true } }
        rig.until("closed: $said", 20_000) { gone || model.session?.id != "term-9" }
        note("terminal: ran, resized, attached twice, 20000 lines in $took ms, closed; said $said")
        rig.onMain {
            other.close()
            model.close()
        }
    }

    @Test
    fun `a scheduled task is made, changed, run and deleted`() {
        val rig = paired()
        val row = rig.rows().first { it.project.name == "reef" }
        val env = row.key.environmentId
        val said = java.util.Collections.synchronizedList(ArrayList<String>())
        val tag = System.currentTimeMillis() % 100000
        val tasks = rig.onMain { dev.terncode.feature.tasks.Tasks(rig.backend::allCalls, { said += it }, rig.mainContext) }
        rig.until("known", 20_000) { tasks.isKnown }
        rig.until("models", 20_000) { rig.backend.catalog(env).catalog.models.isNotEmpty() }
        val m = rig.backend.catalog(env).catalog.models.first()
        val draft = dev.terncode.feature.tasks.TaskDraft(env, title = "Task $tag", prompt = "Do $tag [tern:stream bytes=100 delay=5]", projectId = row.project.id, model = dev.terncode.feature.tasks.TaskModel(m.key.instanceId, m.key.model, m.name, ""), schedule = dev.terncode.feature.tasks.Schedule.Daily("03:30", setOf(1, 3)))
        var made: dev.terncode.feature.tasks.Task? = null
        rig.onMain { tasks.save(draft) { made = it } }
        rig.until("made: $said", 20_000) { made != null && tasks.find(env, made!!.id) != null }
        val id = made!!.id
        fun now() = tasks.find(env, id)
        assertEquals(dev.terncode.feature.tasks.Schedule.Daily("03:30", setOf(1, 3)), now()!!.schedule)
        rig.onMain { tasks.save(dev.terncode.feature.tasks.TaskDraft.of(now()!!).copy(title = "Task $tag b", schedule = dev.terncode.feature.tasks.Schedule.Every(45))) {} }
        rig.until("changed: $said", 20_000) { now()?.title == "Task $tag b" && now()?.schedule == dev.terncode.feature.tasks.Schedule.Every(45) }
        rig.onMain { tasks.setOn(now()!!, false) }
        rig.until("paused: $said", 20_000) { now()?.on == false }
        rig.onMain { tasks.runNow(now()!!) }
        rig.until("it ran: $said", 60_000) { (now()?.runs ?: 0) > 0 && now()?.lastStatus != "running" }
        val line = now()!!.line(tasks.zone(env)) + ", " + now()!!.lastStatus
        var gone = false
        rig.onMain { tasks.delete(now()!!) { gone = true } }
        rig.until("deleted: $said", 20_000) { gone && now() == null }
        note("tasks: made, changed, paused, run ($line), deleted; zone ${tasks.zone(env)}; said $said")
        rig.onMain { tasks.close() }
    }

    @Test
    fun `the machine's localhost through the tunnel`() {
        val rig = paired()
        val row = rig.rows().first()
        val calls = rig.backend.calls(row.key.environmentId)
        val big = ByteArray(3_000_000) { (it * 31).toByte() }
        val page = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        page.createContext("/big") { e ->
            val got = e.requestBody.readBytes()
            val out = big + got
            e.sendResponseHeaders(200, out.size.toLong())
            e.responseBody.use { it.write(out) }
        }
        page.executor = java.util.concurrent.Executors.newCachedThreadPool()
        page.start()
        val port = page.address.port
        val troubles = java.util.Collections.synchronizedList(ArrayList<String>())
        val tunnel = dev.terncode.feature.browser.Tunnel(calls) { p, why -> troubles += "$p $why" }.also { it.isOpen = true }
        val socks = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", tunnel.port))
        val http = okhttp3.OkHttpClient.Builder().proxy(socks).build()
        fun get(p: Int): Result<ByteArray> = runCatching {
            http.newCall(okhttp3.Request.Builder().url("http://localhost:$p/big").post(ByteArray(200_000) { 7 }.toRequestBody()).build()).execute().use { it.body.bytes() }
        }
        // A port nobody asked for is not carried to.
        assertTrue(get(port).isFailure)
        tunnel.ports += port
        val t0 = System.currentTimeMillis()
        val body = get(port).getOrThrow()
        val took = System.currentTimeMillis() - t0
        assertTrue(body.size == big.size + 200_000 && body.copyOf(big.size).contentEquals(big) && body.last() == 7.toByte())
        repeat(5) { assertEquals(body.size, get(port).getOrThrow().size) }
        val dead = java.net.ServerSocket(0).use { it.localPort }
        tunnel.ports += dead
        assertTrue(get(dead).isFailure)
        tunnel.ports += 4783
        assertTrue(get(4783).isFailure)
        assertEquals(listOf("$dead Port", "4783 Port"), troubles.distinct())
        tunnel.close()
        page.stop(0)
        note("tunnel: 3.2 MB in $took ms, again five times; refused: a port nobody asked for, a dead one, the server's own: $troubles")
    }

    @Test
    fun `what waits behind a stop is sent by hand`() {
        val rig = paired()
        val tag = System.currentTimeMillis() % 100000
        val open = launch(rig, "Long $tag [tern:stream bytes=20000 delay=100]")
        rig.until("running", 30_000) { open.view?.let { activeRun(it.runs) } != null }
        val queued = UUID.randomUUID().toString()
        rig.onMain { open.composer.dispatch(ComposerAction.Send(OutgoingMessage(queued, Draft("Later $tag [tern:stream bytes=100 delay=5]"), mode = dev.terncode.feature.composer.model.SendMode.Queue))) }
        rig.until("queued", 30_000) { open.view!!.runs.any { it.status == dev.terncode.protocol.model.RunStatus.Queued } }
        rig.onMain { open.thread.dispatch(ThreadAction.Stop) }
        rig.until("stopped, and can go on", 60_000) { open.thread.frame.value.dock.resume != null }
        val words = open.thread.frame.value.dock.resume!!
        rig.until("can be sent", 10_000) { open.thread.frame.value.dock.canSend }
        val message = open.view!!.runs.first { it.status == dev.terncode.protocol.model.RunStatus.Queued }.userMessageId!!
        rig.onMain { open.thread.dispatch(ThreadAction.SendQueued(dev.terncode.feature.thread.view.Queued(message, ""))) }
        rig.until("the waiting one ran", 60_000) { open.view!!.runs.none { it.status == dev.terncode.protocol.model.RunStatus.Queued } && open.idle() }
        note("stopped: '${words.words}' / '${words.button}'; the waiting message was sent by hand; ${rig.notices}")
        open.close()
    }

    /** Needs the second one too: TERN_SANDBOX=b sandbox.ps1 start. This build may not speak to it: it is known by the link only. */
    @Test
    fun `a thread moves to a linked machine, and its copy can only be read`() {
        val rig = paired()
        val here = rig.backend.calls(rig.backend.inbox.state.value.environments.first().id)
        val other = kotlinx.serialization.json.Json.parseToJsonElement(sandbox("linkcode", "b").lines().first { it.startsWith("{") })
        runBlocking { here.ask("server.updateSettings", buildJsonObject { put("patch", buildJsonObject { put("linkedEnvironmentsEnabled", true) }) }) }
        rig.until("links on", 20_000) { dev.terncode.feature.settings.linksOn(here) }
        fun links() = runBlocking { here.ask("peerLinks.list") }.value.list("links").filter { it.words("status") != "expired" }
        if (links().isEmpty()) runBlocking {
            assertEquals(null, dev.terncode.feature.settings.link(here, dev.terncode.feature.settings.LinkTarget("", "Tern sandbox B", listOf("http://127.0.0.1:4784")), dev.terncode.feature.settings.LinkAccess.Auto, other.words("code")))
        }
        val b = links().single().words("environmentId")
        val tag = "Wander ${System.currentTimeMillis() % 100000}"
        val open = launch(rig, "$tag [tern:stream bytes=100 delay=5]")
        rig.until("idle", 60_000) { open.idle() }
        val option = runBlocking { here.ask("threadHandoff.options", buildJsonObject { put("threadId", open.key.threadId) }, 60_000) }.value.list("options").single { it.words("environmentId") == b }
        val cards = LiveCards(rig.backend, open.key)
        val moved = runBlocking {
            here.ask("threadHandoff.start", buildJsonObject {
                put("threadId", open.key.threadId)
                put("environmentId", b)
                put("projectId", other.words("project"))
            }, 120_000)
        }
        assertEquals(null, moved.trouble(here.name))
        rig.until("the copy says so", 60_000) { (cards.cards.value.singleOrNull() as? dev.terncode.feature.cards.ThreadCard.Moving)?.state == dev.terncode.feature.cards.MoveState.Departed }
        val card = cards.cards.value.single() as dev.terncode.feature.cards.ThreadCard.Moving
        assertTrue(card.closes && card.environmentId == b && card.to.startsWith("thread:import:"), "$card")
        // It stays in the list: the phone does not have the one it goes on as.
        assertTrue(rig.backend.inbox.row(open.key) != null)
        val there = LinkedThread(rig.backend, open.key.environmentId, b, card.to, card.label, tag)
        var seen: ThreadView? = null
        there.watch { v, _ -> seen = v }
        rig.until("read there, through the link; ${there.trouble.value}", 30_000) { there.trouble.value.isEmpty() && seen?.rows?.isNotEmpty() == true }
        note("moved: ${option.words("reason").ifEmpty { "a project of its repository is there" }} -> ${moved.value.words("state")} to ${card.label}")
        there.close()
        cards.close()
        open.close()
    }

    private companion object {
        const val KILLED = 14
    }
}
