package dev.terncode.live

import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.AttachmentKind
import java.io.File
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** When the disk does not take the index: nothing is said to be kept that a process after this one would not find. */
class AttachDiskTest {
    @TempDir
    lateinit var directory: Path

    private val folder get() = File(directory.toFile(), "attached").also { it.mkdirs() }
    private val work = ArrayList<() -> Unit>()
    private val told = ArrayList<String?>()
    private val notices = ArrayList<String>()
    private var asked: () -> Unit = {}
    private val field = "env/t"

    private fun desk() = AttachDesk(
        AttachPorts(folder, { work.add(it) }, { _, missing, _ -> missing() }, { notices += it }, now = { 0 }, isGone = { asked(); false }, prepare = ::asIs),
    ).also { it.load() }

    private fun runAll() {
        while (work.isNotEmpty()) work.removeAt(0)()
    }

    /** Not empty, or the failed write takes it away. */
    private fun block() = check(File(folder, "index.new/x").mkdirs())

    private fun unblock() = check(File(folder, "index.new").deleteRecursively())

    private fun AttachDesk.pick(name: String, during: () -> Unit = {}) = add(field, listOf({
        Picked("$name.txt", "text/plain", kept = { told += it }) {
            during()
            name.byteInputStream()
        }
    }))

    private fun AttachDesk.names() = get(field).map { it.name }

    private fun contents() = folder.listFiles().orEmpty().filter { it.isFile && it.name != "index" }.map(File::readText).toSet()

    @Test
    fun `what cannot be written is not taken and never shown, and what another copy wrote stays`() {
        val desk = desk()
        val seen = HashSet<String>()
        desk.observe { seen += desk.names() }
        desk.pick("lost") {
            // The other one begins later and is done first.
            work.removeAt(0)()
            block()
        }
        desk.pick("safe")
        runAll()
        assertNotNull(told[0])
        assertEquals(null, told[1])
        assertEquals(2, told.size)
        assertEquals(setOf("safe.txt"), seen)
        assertEquals(listOf("lost.txt could not be saved"), notices)
        assertEquals(setOf("safe"), contents())
        unblock()
        // The same recording once more.
        desk.pick("lost")
        runAll()
        assertNotNull(told[2])
        assertEquals(listOf("safe.txt", "lost.txt"), desk().names())
    }

    @Test
    fun `two concurrent copies cannot both take the last attachment slot`() {
        val desk = desk()
        val existing = List(AttachDesk.MOST - 1) { Attachment("id-$it", AttachmentKind.File, "$it.txt", remoteId = "up-$it") }
        desk.give("old", field, "env", existing)
        runAll()
        // The next worker finishes while the first worker is still reading.
        desk.pick("slow") { work.removeAt(0)() }
        desk.pick("first")
        runAll()
        assertEquals(AttachDesk.MOST, desk.names().size)
        assertEquals("first.txt", desk.names().last())
        assertNotNull(told.first())
        assertEquals(null, told.last())
        assertEquals(setOf("first"), contents())
        assertEquals(desk.names(), desk().names())
    }

    @Test
    fun `what is given up while it is written is not there in the next process either`() {
        val desk = desk()
        desk.pick("late")
        asked = {
            if ("late.txt" in File(folder, "index").takeIf { it.exists() }?.readText().orEmpty()) {
                asked = {}
                desk.clear(field)
            }
        }
        runAll()
        assertEquals(listOf<String?>(null), told)
        assertTrue(desk.names().isEmpty())
        assertTrue(desk().names().isEmpty())
        assertEquals(emptySet<String>(), contents())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `what nobody wants any more is not taken, and nothing is said`() {
        val desk = desk()
        var isCancelled = false
        fun put(during: () -> Unit) = desk.add(field, listOf({ Picked("a.txt", "text/plain", kept = { told += it }, isCancelled = { isCancelled }) { during(); "a".byteInputStream() } }))
        put { isCancelled = true }
        runAll()
        put { error("not read at all") }
        runAll()
        isCancelled = false
        put {
            isCancelled = true
            error("cut off")
        }
        runAll()
        assertEquals(listOf<String?>(null, null, null), told)
        assertTrue(desk().names().isEmpty())
        assertEquals(emptySet<String>(), contents())
        assertTrue(notices.isEmpty())
    }

    @Test
    fun `an index that cannot be read is neither replaced nor are its files deleted, and the next process has them`() {
        desk().pick("mine")
        runAll()
        val index = File(folder, "index")
        val hidden = File(directory.toFile(), "hidden")
        val whole = index.readBytes().toList()
        // It is there and gives an error, as a folder does.
        check(index.renameTo(hidden) && File(index, "x").mkdirs())
        desk().run {
            pick("not now")
            runAll()
            forget("other")
            clear(field)
            runAll()
        }
        assertEquals(null, told.last())
        assertTrue(notices.any { "open it again" in it })
        assertEquals(setOf("mine"), contents())
        check(index.deleteRecursively() && hidden.renameTo(index))
        assertEquals(whole, index.readBytes().toList())
        assertEquals(listOf("mine.txt"), desk().names())
    }

    @Test
    fun `a machine removed during a read error cannot recover its files on the next start`() {
        val first = desk()
        first.pick("gone")
        first.add("other/t", listOf({ Picked("stay.txt", "text/plain") { "stay".byteInputStream() } }))
        runAll()
        val index = File(folder, "index")
        val hidden = File(directory.toFile(), "hidden")
        check(index.renameTo(hidden) && File(index, "x").mkdirs())
        desk().forget("env")
        runAll()
        check(index.deleteRecursively() && hidden.renameTo(index))
        val recovered = desk()
        assertTrue(recovered.names().isEmpty())
        assertEquals("stay.txt", recovered["other/t"].single().name)
        runAll()
        assertEquals(setOf("stay"), contents())
        // Pairing it again later must not discard a new file.
        recovered.pick("fresh")
        runAll()
        assertEquals(listOf("fresh.txt"), desk().names())
    }

    @Test
    fun `removal also survives a failed write and another start with the disk still full`() {
        val first = desk()
        first.pick("mine")
        runAll()
        block()
        first.forget("env")
        assertTrue(first.names().isEmpty())
        assertTrue(desk().names().isEmpty())
        unblock()
        assertTrue(desk().names().isEmpty())
        assertTrue(contents().isEmpty())
    }

    @Test
    fun `an index that means nothing does not stand in the way, and its files stay`() {
        desk().pick("mine")
        runAll()
        File(folder, "index").writeText("nothing")
        desk().pick("new")
        runAll()
        assertEquals(listOf("new.txt"), desk().names())
        assertEquals(setOf("mine", "new", "nothing"), contents())
        File(folder, "index").writeText("nothing again")
        assertTrue(desk().names().isEmpty())
        assertEquals(setOf("mine", "new", "nothing", "nothing again"), contents())
        assertEquals(2, notices.count { "Attach them again" in it })
    }

    @Test
    fun `a message whose files could not be written down as its own is not to go`() {
        val desk = desk()
        desk.give("before", field, "env", listOf(Attachment("a", AttachmentKind.File, "a.txt", remoteId = "up-1")))
        runAll()
        assertEquals(1, desk.take(field, "m", desk[field], "env").size)
        work.clear()
        block()
        assertFalse(desk.hold("m"))
        assertTrue(desk.hold("another"), "it has no files")
        unblock()
        assertEquals(listOf("a.txt"), desk().names())
        assertTrue(desk.hold("m"))
        desk().let {
            assertTrue(it.names().isEmpty())
            assertEquals("up-1", it.of("m").single().remoteId)
        }
    }
}
