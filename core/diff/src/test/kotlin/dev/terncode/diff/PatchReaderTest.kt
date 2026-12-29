package dev.terncode.diff

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Against what git itself says about the same two commits (fixtures/diff, tools/diff/make.py). */
class PatchReaderTest {
    private val folder = File(checkNotNull(System.getProperty("tern.fixtures.diff")))
    private fun text(name: String) = File(folder, name).readText()
    private val mixed get() = PatchReader.read(text("mixed.patch"))
    private fun Patch.file(path: String) = files.single { it.path == path }

    @Test
    fun `files, names and kinds of change are git's`() {
        val fields = text("mixed.status").split('\u0000').filter { it.isNotEmpty() }
        val expected = ArrayList<String>()
        var i = 0
        while (i < fields.size) {
            val status = fields[i++]
            expected += if (status[0] == 'R') "R ${fields[i++]} ${fields[i++]}" else "${status[0]} ${fields[i++]}"
        }
        assertEquals(
            expected,
            mixed.files.map {
                when (it.change) {
                    FileChange.Renamed -> "R ${it.oldPath} ${it.newPath}"
                    else -> "${it.change.name[0]} ${it.path}"
                }
            },
        )
        assertNull(mixed.file("new.txt").oldPath)
        assertNull(mixed.file("gone.txt").newPath)
    }

    @Test
    fun `counts are git's, also for lines that look like the head of a file`() {
        val expected = text("mixed.numstat").lines().filter { it.isNotEmpty() }.map { it.split('\t').take(2) }
        assertEquals(expected, mixed.files.map { if (it.isBinary) listOf("-", "-") else listOf("${it.added}", "${it.removed}") })
        val sql = mixed.file("sql/query.sql")
        assertEquals(listOf("-- a/comment", "-- drop it", "++ odd"), (0 until sql.size).filter { sql.kind(it) == LineKind.Removed }.map(sql::text))
        assertEquals(mixed.files.sumOf { it.added }, mixed.added)
    }

    @Test
    fun `both sides can be put together again`() {
        val whole = PatchReader.read(text("whole.patch"))
        for (path in listOf("src/one.kt", "sql/query.sql", "noend.txt", "crlf.txt", "blank.txt")) {
            val file = whole.file(path)
            for ((side, gone) in listOf("old" to LineKind.Added, "new" to LineKind.Removed)) {
                val lines = (0 until file.size).filter { file.kind(it) != gone }
                val text = lines.joinToString("") { file.text(it) + if (file.isUnterminated(it)) "" else "\n" }
                assertEquals(File(folder, "$side/$path").readText(), text, "$side/$path")
                val numbers = lines.map { if (side == "old") file.oldNumber(it) else file.newNumber(it) }
                assertEquals((1..lines.size).toList(), numbers, "$side/$path")
            }
        }
    }

    @Test
    fun `hunks say where they are`() {
        val file = mixed.file("src/one.kt")
        assertTrue(file.hunks.size >= 3)
        assertEquals(0, file.hunks.first().first)
        assertEquals(file.size, file.hunks.last().end)
        for (h in file.hunks) {
            val lines = h.first until h.end
            assertEquals(h.oldCount, lines.count { file.kind(it) != LineKind.Added })
            assertEquals(h.newCount, lines.count { file.kind(it) != LineKind.Removed })
        }
        val crlf = mixed.file("crlf.txt").modes!!
        assertEquals("100644" to "100755", crlf.old to crlf.new)
    }

    @Test
    fun `a patch that was cut off says so and keeps what is there`() {
        val text = text("mixed.patch")
        val cut = PatchReader.read(text.substring(0, text.length - 60) + "\n\n[truncated]")
        assertTrue(cut.isCut)
        assertFalse(mixed.isCut)
        assertEquals(mixed.files.size, cut.files.size)
        assertFalse((0 until cut.files.last().size).any { "[truncated]" in cut.files.last().text(it) })
    }

    @Test
    fun `patches of several repositories are one, each with its folder`() {
        val one = text("mixed.patch")
        val all = Patch.of(listOf(PatchReader.read(one), PatchReader.read(one, "tools/"), PatchReader.read("x\n\n[truncated]")))
        assertEquals(mixed.files.map { it.path } + mixed.files.map { "tools/" + it.path }, all.files.map { it.path })
        assertNull(all.files.single { it.path == "tools/new.txt" }.oldPath)
        assertTrue(all.isCut)
        assertTrue(Patch.EMPTY.isEmpty)
    }

    @Test
    fun `nothing throws, wherever it stops and whatever is in it`() {
        val text = text("mixed.patch")
        for (end in 0..text.length) read(text.substring(0, end))
        for (start in 0..text.length step 3) read(text.substring(start))
        for (odd in listOf("", "\n", "diff --git ", "diff --git \"a", "diff --git a/x b/x\n@@ -1,99999999999 +1 @@\n+x", "diff --git a/x b/x\n@@ -1 +1 @@\n\\", "diff --git \"a/\\\" b", "diff --git \"a/\\")) read(odd)
        assertTrue(PatchReader.read("nothing of a patch").isEmpty)
    }

    private fun read(text: String) = PatchReader.read(text).files.forEach { f ->
        f.path
        for (i in 0 until f.size) f.text(i)
    }

    /** Not a gate: how long the largest patch that T3 sends takes here. */
    @Test
    fun `ten megabytes`() {
        val one = text("whole.patch")
        val text = buildString { while (length < 10_000_000) append(one) }
        repeat(3) {
            val from = System.nanoTime()
            val patch = PatchReader.read(text)
            println("10 MB, ${patch.files.size} files, ${patch.files.sumOf { it.size }} lines: ${(System.nanoTime() - from) / 1_000_000} ms")
        }
    }
}
