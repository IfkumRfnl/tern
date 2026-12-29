package dev.terncode.live

import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.settings.MachineStays
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A new thread that waited for a machine does not go out after that machine was taken off, whatever the disk did meanwhile. */
class BuriedLaunchesTest {
    @TempDir
    lateinit var directory: Path

    private val dir get() = directory.toFile()
    private val folder get() = File(dir, "unsent")
    private fun file(id: String) = File(folder, hashOf(id))

    /** One process, with those machines paired and away. */
    private fun process(vararg machines: String, work: Rig.() -> Unit) = Rig(dir, keepsRows = true).use { rig ->
        rig.backend.load()
        for (m in machines) {
            rig.bring(m, start = false)
            rig.played.isThere = false
        }
        rig.backend.start()
        rig.settle()
        rig.work()
    }

    private fun Rig.queue(machine: String, id: String) = assertTrue(
        backend.unsent.queued(QueuedLaunch(ThreadKey(machine, "t-$id"), id, Draft("Task $id"), buildJsonObject { put("projectId", "p") }, null, "", null, 1)),
    )

    private fun Rig.waiting() = backend.unsent.tasks().map { it.key.removePrefix(UnsentDesk.PENDING) }.toSet()

    private fun Rig.remove(anyway: Boolean = true) = runBlocking { backend.removeMachine("env", anyway) }

    @Test
    fun `one that could not be read when its machine went does not come back with it, and all others do`() {
        process("env", "env2") {
            queue("env", "a")
            queue("env2", "b")
        }
        val (a, b) = listOf("a", "b").map { file(it).readBytes() }
        // One is cut off, the other nothing at all.
        file("a").writeBytes(a.copyOf(a.size / 2))
        file("b").writeBytes(ByteArray(0))
        process("env", "env2") {
            assertNull(remove(), "one damaged file does not hold up a machine")
            // Paired again in the same process, with something new.
            bring("env", start = false)
            queue("env", "new")
        }
        file("a").writeBytes(a)
        file("b").writeBytes(b)
        process("env", "env2") {
            assertEquals(setOf("b", "new"), waiting())
            assertTrue(backend.sends(ThreadKey("env", "t-a")).all.isEmpty())
            assertTrue(!file("a").exists())
        }
        process("env", "env2") { assertEquals(setOf("b", "new"), waiting()) }
        assertTrue(File(dir, "unsent-gone").list().orEmpty().none { it.startsWith(hashOf("a")) })
    }

    @Test
    fun `one that can be read again is said before its machine goes`() {
        process("env") { queue("env", "a") }
        val whole = file("a").readBytes()
        file("a").writeBytes(ByteArray(0))
        process("env") {
            file("a").writeBytes(whole)
            played.isThere = true
            onSync { machine.retryNow() }
            until("online") { machine.isOnline && backend.inbox.environment("env")?.link?.online == true }
            assertTrue((remove(anyway = false) as MachineStays.WouldLose).words.startsWith("Something you did"))
            assertEquals(setOf("a"), waiting())
            // Nor by what else happens in the inbox before the user has answered.
            played.shell(PlayedMachine.snapshot(PlayedMachine.row("t")), PlayedMachine.SYNCED)
            until("rows") { backend.inbox.state.value.projects.isNotEmpty() }
            settle()
            assertTrue(backend.sends(ThreadKey("env", "t-a")).all.isEmpty(), "looking is not sending")
            assertEquals(setOf("a"), waiting())
            assertNull(remove())
            assertTrue(!file("a").exists())
        }
    }

    @Test
    fun `a machine stays when nobody can say or write down what waits for it`() {
        process("env") { queue("env", "a") }
        val whole = file("a").readBytes()
        val aside = File(dir, "aside")
        check(folder.renameTo(aside))
        folder.writeText("cannot be listed")
        process("env") {
            assertEquals(MachineStays.NotNow, remove())
            assertNotNull(backend.machine("env"))
            assertTrue(notices.any { "was not taken off" in it })
            check(folder.delete() && aside.renameTo(folder))
        }
        file("a").writeBytes(ByteArray(0))
        File(dir, "unsent-gone").let { it.deleteRecursively(); it.writeText("no folder") }
        process("env") {
            assertEquals(MachineStays.NotNow, remove())
            assertNotNull(backend.machine("env"))
        }
        file("a").writeBytes(whole)
        File(dir, "unsent-gone").delete()
        process("env") { assertEquals(setOf("a"), waiting()) }
    }

    @Test
    fun `a known task keeps its machine while the phone cannot delete it or record its removal`() {
        process("env") {
            queue("env", "a")
            val before = file("a").readBytes()
            check(file("a").delete() && File(file("a"), "child").mkdirs())
            val blocked = File(dir, "unsent-gone")
            blocked.writeText("no folder")
            assertEquals(MachineStays.NotNow, remove())
            assertNotNull(backend.machine("env"))
            assertEquals(setOf("a"), waiting())
            check(blocked.delete() && file("a").deleteRecursively())
            file("a").writeBytes(before)
            assertNull(remove())
        }
        process("env") { assertTrue(waiting().isEmpty()) }
    }

    @Test
    fun `one that was sent or went with its machine and whose file stays does not go out again`() {
        process("env", "env2") {
            queue("env", "a")
            queue("env2", "b")
            val files = listOf("a", "b").associateWith { file(it).readBytes() }
            // A folder with something in it is not deleted.
            for (id in files.keys) check(file(id).delete() && File(file(id), "x").mkdirs())
            backend.unsent.done("b")
            assertNull(remove())
            for ((id, bytes) in files) {
                check(file(id).deleteRecursively())
                file(id).writeBytes(bytes)
            }
        }
        process("env", "env2") {
            assertTrue(waiting().isEmpty())
            assertTrue(folder.list().orEmpty().isEmpty())
            // The same message, queued once more by the user, counts.
            queue("env2", "b")
        }
        process("env", "env2") { assertEquals(setOf("b"), waiting()) }
    }

    @Test
    fun `an old one does not come back when the same message could not be written anew`() {
        process("env") { queue("env", "a") }
        val old = file("a").readBytes()
        process("env") {
            check(file("a").delete() && File(file("a"), "x").mkdirs())
            backend.unsent.done("a")
            check(file("a").deleteRecursively())
            file("a").writeBytes(old)
            // The new one cannot be written.
            val next = File(folder, hashOf("a") + ".new")
            check(File(next, "x").mkdirs())
            assertTrue(!backend.unsent.queued(QueuedLaunch(ThreadKey("env", "t-a"), "a", Draft("Anew"), buildJsonObject { }, null, "", null, 2)))
            check(next.deleteRecursively())
        }
        process("env") { assertTrue(waiting().isEmpty()) }
    }
}
