package dev.terncode.live

import dev.terncode.feature.composer.model.ContextReferences
import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.ThreadLoad
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A machine that is taken off the phone leaves nothing there, and takes nothing of another one along. */
class MachineGoneTest {
    @TempDir
    lateinit var directory: Path

    private val dir get() = directory.toFile()
    private val key = ThreadKey("env", "t")
    private val other = ThreadKey("env2", "t")

    private fun Rig.remove() {
        assertNull(runBlocking { backend.removeMachine("env", anyway = true) })
        until("machine gone") { backend.inbox.state.value.environments.none { it.id == "env" } }
        settleMain()
    }

    private fun words(key: ThreadKey) = KeptWords(File(dir, "words")).also { it.load() }.next("${key.environmentId}/${key.threadId}")?.draft?.text

    private fun draft(key: ThreadKey) = Drafts(File(dir, "drafts")).also { it.load() }["${key.environmentId}/${key.threadId}"].text

    @Test
    fun `words, chips and projects go with their machine, and those of another stay`() {
        Rig(dir, keepsRows = true).live(PlayedMachine.row("t")).use { rig ->
            val b = rig.backend
            for (k in listOf(key, other)) {
                b.contexts.add(k, ContextPiece("environment_x", "Made up", ContextReferences.environment("x", "Made up")))
                QueuedEdit.back(b, k, "An edit", id = "edit-${k.environmentId}")
                b.drafts.save(Drafts.key(k.environmentId, k.threadId), Draft("A draft"))
            }
            b.drafts.flush()
            b.keep.flush()
            val icons = IconFiles(File(dir, "project-icons"))
            val icon = icons.place("env", "/x/reef", null)
            assertTrue(icons.open(icon))
            icon.plain.writeText("icon")
            assertTrue(b.projectList.value.isNotEmpty())
            rig.remove()
            assertFalse(icon.plain.exists())
            // What comes too late for it.
            QueuedEdit.back(b, key, "Late", id = "late")
            b.drafts.save("env/t", Draft("Late"))
            b.contexts.add(ThreadKey("env", "t3"), ContextPiece("environment_x", "Made up", ContextReferences.environment("x", "Made up")))
            b.drafts.flush()
            b.keep.flush()

            assertNull(words(key))
            assertEquals("", draft(key))
            assertTrue(b.contexts.chips(key).isEmpty())
            assertEquals(ComposerKeep.Kept(), ComposerKeep(File(dir, "composer"))[key])
            assertEquals(ComposerKeep.Kept(), ComposerKeep(File(dir, "composer"))[ThreadKey("env", "t3")])
            assertTrue(b.projectList.value.isEmpty())
            assertEquals("", b.projectPath("env", "p"))

            assertEquals("An edit", words(other))
            assertEquals("A draft", draft(other))
            assertEquals(1, b.contexts.chips(other).size)
            assertEquals(1, ComposerKeep(File(dir, "composer"))[other].contexts.size)
        }
    }

    @Test
    fun `a new thread that waited for it is not listed any more, and one paired again starts clean`() {
        Rig(dir, keepsRows = true).live(PlayedMachine.row("t")).use { rig ->
            val b = rig.backend
            rig.played.httpThread = { ThreadLoad.Missing }
            val screen = rig.onMain { LiveNewThread(b) }
            rig.until("models") { screen.composer.state.value.run.model.model == "tern-fast" }
            rig.played.lose(comesBack = false)
            rig.until("offline") { !rig.machine.isOnline && b.inbox.environment("env")?.link?.online == false }
            // One in the outbox, one that the outbox does not know.
            rig.onMain { screen.launch(OutgoingMessage("m1", Draft("In the folder"))) }
            b.sends(ThreadKey("env", "w")).launchOnline(buildJsonObject { put("projectId", "p") }, null, "", OutgoingMessage("m2", Draft("In a worktree")))
            rig.until("both wait") { b.inbox.state.value.unsent.size == 2 }
            assertNotNull(runBlocking { b.removeMachine("env", anyway = false) })
            assertEquals(2, b.unsent.tasks().size)

            rig.remove()
            b.drafts.flush()
            assertTrue(b.unsent.tasks().isEmpty())
            rig.until("not listed") { b.inbox.state.value.unsent.isEmpty() }
            assertTrue(File(dir, "unsent").listFiles().orEmpty().isEmpty())
            assertTrue(File(dir, "words").listFiles().orEmpty().isEmpty())
            assertEquals("", Drafts(File(dir, "drafts")).also { it.load() }[Drafts.NEW].text)

            rig.bring(start = false)
            rig.until("back") { rig.machine.isOnline }
            assertTrue(b.sends(ThreadKey("env", "w")).all.isEmpty())
            b.drafts.save("env/t", Draft("Anew"))
            b.drafts.flush()
            assertEquals("Anew", draft(key))
        }
    }
}
