package dev.terncode.diff

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RowsTest {
    private val mixed = PatchReader.read(File(checkNotNull(System.getProperty("tern.fixtures.diff")), "mixed.patch").readText())
    private fun index(path: String) = mixed.files.indexOfFirst { it.path == path }
    private fun all(rows: Rows) = List(rows.size) { rows[it] }

    @Test
    fun `every line of every file once, in order, below its head`() {
        val rows = all(Rows.of(mixed))
        for ((i, file) in mixed.files.withIndex()) {
            val own = rows.filter { it.file == i }
            assertEquals(Row.Head(i, true), own.first())
            assertEquals((0 until file.size).toList(), own.filterIsInstance<Row.Line>().map { it.line })
            assertEquals(file.hunks.size, own.count { it is Row.Gap })
        }
        assertEquals(rows.map { it.file }, rows.map { it.file }.sorted())
        assertEquals(Row.Note(index("picture.bin"), NoteKind.Binary), rows.single { it is Row.Note && it.file == index("picture.bin") })
        assertEquals(Row.Note(index("same/to.txt"), NoteKind.Moved), rows.single { it is Row.Note && it.file == index("same/to.txt") })
    }

    @Test
    fun `a fold leaves the head and moves the rest up`() {
        val rows = Rows.of(mixed)
        val one = index("src/one.kt") - 1
        val folded = rows.toggled(one)
        assertEquals(rows.size - (1 + mixed.files[one].hunks.size + mixed.files[one].size) + 1, folded.size)
        assertEquals(Row.Head(one, false), folded[folded.startOf(one)])
        assertEquals(Row.Head(one + 1, true), folded[folded.startOf(one) + 1])
        assertEquals(all(rows), all(folded.toggled(one)))
    }

    @Test
    fun `the gap is what is between two hunks in the new file`() {
        val at = index("src/one.kt")
        val file = mixed.files[at]
        val gaps = all(Rows.of(mixed)).filterIsInstance<Row.Gap>().filter { it.file == at }
        assertEquals(0, gaps.first().skipped)
        for (i in 1 until gaps.size) {
            val last = file.newNumber((0 until file.hunks[i - 1].end).last { file.kind(it) != LineKind.Removed })
            val next = file.newNumber((file.hunks[i].first until file.hunks[i].end).first { file.kind(it) != LineKind.Removed })
            assertEquals(next - last - 1, gaps[i].skipped)
        }
    }

    @Test
    fun `large and non-text files open folded, and an empty patch has no rows`() {
        val big = "diff --git a/big b/big\n--- a/big\n+++ b/big\n@@ -0,0 +1,401 @@\n" + "+x\n".repeat(401) + "diff --git a/s b/s\n--- a/s\n+++ b/s\n@@ -1 +1 @@\n-a\n+b\n" +
            "diff --git a/i.png b/i.png\n--- a/i.png\n+++ b/i.png\n@@ -1 +1 @@\n-a\n+b\n"
        val rows = Rows.of(PatchReader.read(big))
        assertTrue(rows.isFolded(0))
        assertFalse(rows.isFolded(1))
        assertTrue(rows.isFolded(2), "not text")
        assertEquals(0, Rows.of(PatchReader.read("")).size)
    }

    @Test
    fun `words that differ, in whole words and by pairs`() {
        val patch = PatchReader.read("diff --git a/x b/x\n--- a/x\n+++ b/x\n@@ -1,3 +1,3 @@\n-val ops = queue.all()\n-gone\n+val ops = queue.lanes()\n same\n+new\n")
        val file = patch.files.single()
        val words = Words(file)
        fun marked(i: Int) = words.of(i).let { file.text(i).substring(it.from, it.to) }
        assertEquals(listOf("all", "", "lanes", "", ""), (0 until file.size).map(::marked))
        assertNull(Words.differing("completely", "other thing"))
        assertEquals("" to "", Words.differing("same", "same")!!.let { (a, b) -> "same".substring(a.from, a.to) to "same".substring(b.from, b.to) })
    }
}
