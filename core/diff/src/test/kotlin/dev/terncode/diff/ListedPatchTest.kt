package dev.terncode.diff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ListedPatchTest {
    private fun listed(name: String, added: Int) = PatchFile.listed(name, name, FileChange.Modified, added, 0)

    @Test
    fun `a listed file keeps its counts and gets its rows when it is read`() {
        val listing = Any()
        val before = Rows.of(Patch.listed(listOf(listed("a.kt", 9), listed("big.kt", 900)), listing))
        assertEquals(909, before.patch.added)
        assertEquals(Row.Note(0, NoteKind.Unread), before[1])
        assertTrue(before.isFolded(1), "a large one is not read before it is opened")
        val read = PatchReader.read("diff --git a/a.kt b/a.kt\n--- a/a.kt\n+++ b/a.kt\n@@ -1 +1,2 @@\n one\n+two\n").files.single().counted(9, 0, isCut = true)
        val after = before.reading(Patch.listed(listOf(read, before.patch.files[1]), listing))
        assertEquals(9, after.patch.files[0].added)
        assertEquals(Row.Note(0, NoteKind.Cut), after[after.startOf(1) - 1])
        assertEquals(Row.Head(1, false), after[after.startOf(1)])
    }
}
