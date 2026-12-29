package dev.terncode.diff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContextRowsTest {
    // Old: l1..l10. New: l1, l2, L3 (changed), l4..l8, l9 removed, l10, l11 added.
    private val old = (1..10).joinToString("") { "l$it\n" }
    private val new = "l1\nl2\nL3\nl4\nl5\nl6\nl7\nl8\nl10\nl11\n"
    private val patch = PatchReader.read(
        """
        diff --git a/f.txt b/f.txt
        --- a/f.txt
        +++ b/f.txt
        @@ -2,2 +2,2 @@
         l2
        -l3
        +L3
        @@ -8,3 +8,3 @@
         l8
        -l9
         l10
        +l11
        """.trimIndent() + "\n",
    )

    @Test
    fun `opened gaps show the left out lines at their numbers in both sides`() {
        val file = patch.files.single()
        val text = FileText.of(old, new)
        assertTrue(text.fits(file))
        var rows = Rows.of(patch).withText(0, text)
        // Head, gap 1 (l1), 3 lines, gap 2 (l4..l7), 4 lines; nothing after the last hunk (the file ends there).
        assertEquals(1 + 1 + 3 + 1 + 4, rows.size)
        rows = rows.opening(0, 0).opening(0, 1)
        val context = (0 until rows.size).map { rows[it] }.filterIsInstance<Row.Context>()
        assertEquals(listOf(1, 4, 5, 6, 7), context.map { it.new })
        assertEquals(listOf(1, 4, 5, 6, 7), context.map { it.old })
        assertEquals(listOf("l1", "l4", "l5", "l6", "l7"), context.map { rows.contextText(it) })
        assertEquals(Row.Line(0, 0), rows[2])
    }

    @Test
    fun `lines after the last hunk have a gap of their own once the file is known, with the old side moved`() {
        val longer = FileText.of("$old" + "t1\nt2\n", new + "t1\nt2\n")
        var rows = Rows.of(patch).withText(0, longer)
        val gap = rows[rows.size - 1] as Row.Gap
        assertEquals(2, gap.skipped)
        rows = rows.opening(0, gap.hunk)
        assertEquals(Row.Context(0, 11, 11), rows[rows.size - 2])
        assertEquals("t2", rows.contextText(rows[rows.size - 1] as Row.Context))
    }

    @Test
    fun `a file that changed since the patch was read is not put between its hunks`() {
        val file = patch.files.single()
        assertFalse(FileText.of(old, new.replace("l10", "l10 changed")).fits(file))
        assertFalse(FileText.of(old, new + "more\n").fits(file))
    }
}
