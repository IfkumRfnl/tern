package dev.terncode.live

import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.net.Uploaded
import java.io.File
import java.nio.file.Path
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** "Discard draft" in the list, confirmed by the user: nothing of that draft comes back, and nothing else goes with it. */
class DraftDiscardTest {
    @TempDir
    lateinit var directory: Path

    private fun Rig.pick(field: String, name: String) =
        onMain { backend.attachments.add(field, listOf({ Picked(name, "text/plain") { "bytes of $name".byteInputStream() } })) }

    private fun piece(id: String) = ContextPiece(id, id, JsonObject(emptyMap()))

    @Test
    fun `the words, files and context go from the screen's source and from the disk, and another draft keeps its own`() {
        val dir = directory.toFile()
        val uploads = PlayedUploads()
        val other = Drafts.key("env", "t")
        Rig(dir, uploads = uploads).use { rig ->
            rig.live(PlayedMachine.row("t"))
            val b = rig.backend
            // As long as the process lives, as the screen's own is.
            val source = rig.onMain { LiveNewThread(b) }
            fun side() = source.composer.state.value.thread
            rig.onMain {
                source.composer.dispatch(ComposerAction.SaveDraft(Draft("thrown away")))
                b.contexts.add(ContextDesk.NEW, piece("thrown-away"))
                b.contexts.add(ThreadKey("env", "t"), piece("stays"))
                b.drafts.save(other, Draft("stays"))
            }
            rig.pick(other, "stays.txt")
            rig.pick(Drafts.NEW, "gone.txt")
            // Nobody has the other thread open, so its file waits.
            rig.until("upload") { uploads.jobs.size == 1 && b.attachments[other].size == 1 }
            rig.onSync { uploads.jobs.single().done(Uploaded.Done("up-gone")) }
            rig.until("all of it") { side().let { it.draft.text == "thrown away" && it.attachments.singleOrNull()?.remoteId == "up-gone" && it.context.size == 1 } }
            assertEquals(listOf(UnsentDesk.DRAFT), b.unsent.tasks().map { it.key })

            rig.onMain {
                b.unsent.discard(UnsentDesk.DRAFT)
                assertEquals(Draft(), side().draft, "the next screen would show it again")
                assertTrue(side().attachments.isEmpty() && side().context.isEmpty())
                assertEquals(1, side().discards, "a field that is open is not told")
            }
            assertTrue(b.unsent.tasks().isEmpty())
            rig.until("not kept on the machine either") { uploads.released.toList() == listOf("up-gone") }
            rig.pick(Drafts.NEW, "since.txt")
            rig.until("picked since") { side().attachments.singleOrNull()?.name == "since.txt" }
            rig.settle()
        }
        // At once: not only after the second that an emptied draft is given.
        Rig(dir, uploads = PlayedUploads()).use { rig ->
            rig.backend.load()
            rig.live(PlayedMachine.row("t"))
            rig.backend.attachments.load()
            val side = rig.onMain { LiveNewThread(rig.backend) }.composer.state.value.thread
            assertEquals(Draft(), side.draft)
            assertEquals(listOf("since.txt"), side.attachments.map { it.name })
            assertTrue(side.context.isEmpty())
            assertEquals("stays", rig.backend.drafts[other].text)
            assertEquals(listOf("stays.txt"), rig.backend.attachments[other].map { it.name })
            assertEquals(listOf("stays"), rig.backend.contexts[ThreadKey("env", "t")].map { it.id })
        }
    }

    // The workers of the files: the test says when each does.

    private val work = ArrayList<() -> Unit>()

    private fun desk() = AttachDesk(AttachPorts(directory.toFile(), { work.add(it) }, { _, missing, _ -> missing() }, { }, isGone = { false }, prepare = ::asIs))

    private fun runAll() {
        while (work.isNotEmpty()) work.removeAt(0)()
    }

    private fun AttachDesk.pick(name: String) = add(Drafts.NEW, listOf({ Picked("$name.txt", "text/plain") { name.byteInputStream() } }))

    private fun AttachDesk.names() = get(Drafts.NEW).map { it.name.removeSuffix(".txt") }

    private fun kept() = directory.toFile().listFiles().orEmpty().filter { it.name != "index" && !it.name.endsWith(".new") }.map(File::readText).toSet()

    @Test
    fun `a discard before the files of the last process were read takes those of the draft, not a message's and not later ones`() {
        fun row(id: String, message: String?) = AttachmentRow(
            Drafts.NEW, Attachment(id, AttachmentKind.File, "$id.txt", mime = "text/plain", size = 1, remoteId = "up-$id"), "env", System.currentTimeMillis(), message, isStored = false,
        ).also { File(directory.toFile(), id).writeText(id) }
        assertTrue(AttachmentIndex(directory.toFile()) { }.write(listOf(row("draft", null), row("held", "m"))))
        val desk = desk()
        desk.pick("being read")
        val reading = work.removeAt(0)
        desk.discard(Drafts.NEW)
        desk.pick("since")
        val since = work.removeAt(work.lastIndex)
        since()
        reading()
        runAll()
        assertEquals(listOf("since"), desk.names())
        assertEquals(setOf("since", "held"), kept())
        val next = desk().also { it.load() }
        assertEquals(listOf("since"), next.names())
        assertEquals("up-held", next.of("m").single().remoteId)
    }
}
