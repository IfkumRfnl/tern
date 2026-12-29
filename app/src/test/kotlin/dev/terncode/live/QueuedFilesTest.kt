package dev.terncode.live

import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.newthread.NewThreadAction
import dev.terncode.feature.composer.newthread.ProjectRef
import dev.terncode.feature.composer.newthread.canLaunch
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.net.Uploaded
import java.io.File
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The files of a new thread that waits for its machine are that thread's, whatever happens to the process: no other machine gets them. */
class QueuedFilesTest {
    @TempDir
    lateinit var directory: Path

    private val dir get() = directory.toFile()

    private fun files() = File(dir, "attached").listFiles().orEmpty().map { it.name }.filter { it != "index" && !it.endsWith(".new") }

    /** A process that queues a worktree launch with a file for "env", and ends. */
    private fun queue(): ThreadKey {
        val uploads = PlayedUploads()
        Rig(dir, uploads = uploads, keepsRows = true).live(PlayedMachine.row("other")).use { rig ->
            val b = rig.backend
            val project = ProjectRef("env", "p")
            val screen = rig.onMain {
                b.givenPlace = GivenPlace(project, "/w/worktree", "a-branch")
                LiveNewThread(b).also { it.dispatch(NewThreadAction.PickProject(project)) }
            }
            rig.until("models") { screen.composer.state.value.run.model.model == "tern-fast" }
            b.attachments.add(Drafts.NEW, listOf({ Picked("file.txt", "text/plain") { "test".byteInputStream() } }))
            rig.until("upload") { uploads.jobs.size == 1 }
            rig.onSync { uploads.jobs.single().done(Uploaded.Done("up-id")) }
            rig.until("uploaded") { b.attachments[Drafts.NEW].singleOrNull()?.remoteId == "up-id" }
            rig.played.lose(comesBack = false)
            rig.until("offline") { !rig.machine.isOnline && b.inbox.environment("env")?.link?.online == false }
            val launched = rig.onMain {
                check(canLaunch(screen.state.value) && screen.settle())
                screen.launch(OutgoingMessage("m", Draft("Start with file"), attachments = screen.composer.state.value.thread.attachments))
            }
            rig.until("queued") { b.inbox.state.value.unsent.any { it.threadId == launched.threadId } }
            return ThreadKey("env", launched.threadId)
        }
    }

    /** The next process, with "env" still away. */
    private fun Rig.again(key: ThreadKey): Rig {
        backend.load()
        bring(start = false)
        played.isThere = false
        backend.start()
        until("still queued, with its file") { backend.sends(key).all.singleOrNull()?.attachments?.singleOrNull()?.remoteId == "up-id" }
        settle()
        return this
    }

    private fun otherMachineGetsNothing(isPicked: Boolean) {
        val key = queue()
        Rig(dir, keepsRows = true).use { rig ->
            rig.again(key)
            val b = rig.backend
            if (!isPicked) b.prefs.change { it.copy(lastProject = false) }
            val another = rig.onMain { LiveNewThread(b) }
            assertTrue(another.composer.state.value.thread.attachments.isEmpty())
            val other = PlayedUploads()
            rig.uploads = other
            rig.bring("env2", start = false)
            rig.until("the other machine") { rig.machine.isOnline && rig.played.shellSink != null }
            rig.played.shell(PlayedMachine.snapshot(PlayedMachine.row("t2")).replace("\"p\"", "\"p2\""), PlayedMachine.SYNCED)
            rig.until("its project") { b.inbox.state.value.projects.any { it.environmentId == "env2" && it.id == "p2" } }
            if (isPicked) rig.onMain { another.dispatch(NewThreadAction.PickProject(ProjectRef("env2", "p2"), moveFiles = true)) }
            rig.until("its project is chosen") { another.state.value.project == ProjectRef("env2", "p2") }
            rig.settle()
            assertTrue(other.jobs.isEmpty())
            assertEquals("up-id", b.sends(key).all.single().attachments.single().remoteId)
        }
        // And in the process after that one.
        Rig(dir, keepsRows = true).use { it.again(key) }
        assertEquals(1, files().size)
    }

    @Test
    fun `a queued file does not go to another machine that the user picks`() = otherMachineGetsNothing(isPicked = true)

    @Test
    fun `a queued file does not go to another machine that the app picks`() = otherMachineGetsNothing(isPicked = false)

    @Test
    fun `an unreadable launch still owns its file until the launch can be read again`() {
        val key = queue()
        val folder = File(dir, "unsent")
        val launch = folder.listFiles()!!.single()
        fun stillHeld() = Rig(dir, keepsRows = true).use { rig ->
            rig.backend.load()
            rig.bring(start = false)
            rig.played.isThere = false
            rig.backend.start()
            rig.settle()
            assertTrue(rig.backend.attachments[Drafts.NEW].isEmpty(), "the next project would get this file")
            assertEquals("up-id", rig.backend.attachments.of("m").single().remoteId)
        }
        val saved = launch.readBytes()
        launch.writeBytes(byteArrayOf(0))
        stillHeld()
        launch.writeBytes(saved)
        val aside = File(dir, "aside")
        check(folder.renameTo(aside))
        folder.writeText("cannot list")
        stillHeld()
        check(folder.delete() && aside.renameTo(folder))
        Rig(dir, keepsRows = true).use { it.again(key) }
    }

    @Test
    fun `a queued launch that is deleted takes its file along`() {
        val key = queue()
        Rig(dir, keepsRows = true).use { rig ->
            rig.again(key)
            rig.onMain { rig.backend.unsent.discard(UnsentDesk.PENDING + "m") }
            rig.until("gone") { files().isEmpty() && rig.backend.unsent.tasks().isEmpty() }
            assertTrue(rig.backend.attachments[Drafts.NEW].isEmpty())
        }
        nothingIsLeft()
    }

    @Test
    fun `a failed deletion leaves the task paused with its file until the user can retry`() {
        val key = queue()
        val id = UnsentDesk.PENDING + "m"
        Rig(dir, keepsRows = true).use { rig ->
            rig.again(key)
            val b = rig.backend
            val launch = File(dir, "unsent").listFiles()!!.single()
            val saved = launch.readBytes()
            // Neither deleting the launch nor recording its removal is possible.
            val obstruction = File(launch, "child")
            check(launch.delete() && obstruction.mkdirs())
            val markers = File(dir, "unsent-gone")
            markers.writeText("busy")
            rig.onMain { b.unsent.discard(id) }
            rig.settle()
            assertEquals(listOf(id), b.unsent.tasks().map { it.key })
            assertTrue(rig.notices.isNotEmpty(), "the user must know deletion failed")
            assertEquals("up-id", b.attachments.of("m").single().remoteId)
            rig.played.isThere = true
            rig.onSync { rig.machine.retryNow() }
            rig.until("back online") { rig.machine.isOnline && b.inbox.environment("env")?.link?.online == true }
            rig.settle()
            assertTrue(b.sends(key).all.isEmpty(), "reconnecting must not send it")
            check(obstruction.delete() && launch.delete() && markers.delete())
            launch.writeBytes(saved)
            rig.onMain { b.unsent.discard(id) }
            rig.until("deleted") { b.unsent.tasks().isEmpty() && files().isEmpty() && !launch.exists() }
        }
        nothingIsLeft()
    }

    /** In the process after that one. */
    private fun nothingIsLeft() = Rig(dir, keepsRows = true).use { rig ->
        rig.backend.load()
        rig.bring(start = false)
        rig.played.isThere = false
        rig.backend.start()
        rig.settle()
        assertTrue(rig.backend.unsent.tasks().isEmpty())
        assertTrue(rig.backend.attachments[Drafts.NEW].isEmpty())
        assertEquals("", rig.backend.drafts[Drafts.NEW].text)
    }

    @Test
    fun `a queued launch can be deleted as soon as it is listed again`() {
        queue()
        Rig(dir, keepsRows = true).use { rig ->
            val b = rig.backend
            b.load()
            rig.bring(start = false)
            rig.played.isThere = false
            b.start()
            // At once: its Sends has only begun to wait.
            b.unsent.discard(UnsentDesk.PENDING + "m")
            assertTrue(b.unsent.tasks().isEmpty())
            rig.until("gone") { files().isEmpty() }
            rig.settle()
            assertTrue(b.unsent.tasks().isEmpty())
            assertTrue(rig.notices.isEmpty()) { rig.notices.toString() }
        }
        nothingIsLeft()
    }

    @Test
    fun `a queued launch that is deleted before its machine is known takes its file along`() {
        queue()
        Rig(dir, keepsRows = true).use { rig ->
            rig.backend.attachments.load()
            rig.backend.unsent.start()
            rig.onMain { rig.backend.unsent.discard(UnsentDesk.PENDING + "m") }
            rig.until("gone") { files().isEmpty() }
            assertTrue(File(dir, "unsent").listFiles().orEmpty().isEmpty())
        }
    }
}
