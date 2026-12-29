package dev.terncode.live

import java.io.File
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The workers of the files may come late and in any order: the test says when each does. */
class AttachSweepTest {
    @TempDir
    lateinit var directory: Path

    private val work = ArrayList<() -> Unit>()
    private val gone = HashSet<String>()
    private val told = ArrayList<String?>()
    private val notices = ArrayList<String>()
    private val prefix = "env/t#edit/"

    private fun desk() = AttachDesk(AttachPorts(directory.toFile(), { work.add(it) }, { _, missing, _ -> missing() }, { notices += it }, isGone = { it in gone }, prepare = ::asIs))

    private fun runAll() {
        while (work.isNotEmpty()) work.removeAt(0)()
    }

    private fun AttachDesk.pick(field: String, name: String, during: () -> Unit = {}) = add(field, listOf({
        Picked("$name.txt", "text/plain", kept = { told += it }) {
            during()
            name.byteInputStream()
        }
    }))

    private fun AttachDesk.names(field: String) = get(field).map { it.name.removeSuffix(".txt") }

    private fun kept() = directory.toFile().listFiles().orEmpty().filter { it.name != "index" && !it.name.endsWith(".new") }.map(File::readText).toSet()

    @Test
    fun `a late sweep takes what was there before it, on the disk too, and not what was picked since`() {
        desk().run {
            pick(prefix + "m", "from another process")
            pick("env/t", "of the thread")
            runAll()
        }
        val desk = desk()
        desk.pick(prefix + "m", "of an edit before")
        val before = work.removeAt(0)
        desk.sweep(prefix)
        val sweep = work.removeAt(0)
        desk.pick(prefix + "m", "fresh")
        runAll()
        assertTrue("fresh" in desk.names(prefix + "m"))
        sweep()
        // And a copy that was begun before the sweep and ends after it.
        before()
        runAll()
        assertEquals(listOf("fresh"), desk.names(prefix + "m"))
        assertEquals(setOf("fresh", "of the thread"), kept())
        assertEquals(null, told.last())
        assertEquals(listOf("fresh"), desk().also { it.load() }.names(prefix + "m"))
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `an edit that is given up while its file is read gets it no more, and the next one is not touched`() {
        val desk = desk()
        desk.pick(prefix + "m", "given up") { desk.clear(prefix + "m") }
        desk.pick(prefix + "n", "of another")
        runAll()
        desk.pick(prefix + "m", "anew")
        runAll()
        assertEquals(listOf("anew"), desk.names(prefix + "m"))
        assertEquals(listOf("of another"), desk.names(prefix + "n"))
        assertEquals(setOf("anew", "of another"), kept())
        assertEquals(null, told.first())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `a copy that ends after its machine was forgotten leaves nothing and is not said to be kept`() {
        val desk = desk()
        desk.pick("env/t", "late") {
            gone += "env"
            desk.forget("env")
        }
        runAll()
        assertEquals(emptySet<String>(), kept())
        assertEquals(listOf<String?>(null), told)
        assertTrue(desk["env/t"].isEmpty())
    }
}
