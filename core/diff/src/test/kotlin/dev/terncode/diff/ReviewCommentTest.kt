// The first case is T3 Code's own at 2fe9f932 (MIT, see NOTICE): apps/mobile/src/features/review/reviewCommentSelection.test.ts.
package dev.terncode.diff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReviewCommentTest {
    private val patch = PatchReader.read(
        """
        diff --git a/apps/demo/src/main.ts b/apps/demo/src/main.ts
        --- a/apps/demo/src/main.ts
        +++ b/apps/demo/src/main.ts
        @@ -7,3 +7,4 @@ fun main
        -const retryLimit = 2;
        +const retryLimit = 4;
         const a = 1;
        +const b = 2;
         const c = 3;
        @@ -40,2 +41,1 @@
         keep();
        -drop();

        """.trimIndent(),
    )
    private val file = patch.files.single()

    @Test
    fun `a removed and an added line are one line 7`() {
        val c = ReviewComment.of("section-1", "Working tree", file, 1, 0, "  Please keep this configurable. ")
        assertEquals(0, c.startIndex)
        assertEquals(1, c.endIndex)
        assertEquals("7", c.rangeLabel)
        assertEquals("Please keep this configurable.", c.text)
        assertEquals("@@ -7,1 +7,1 @@\n-const retryLimit = 2;\n+const retryLimit = 4;", c.diff)
        assertEquals("main.ts 7", c.label)
    }

    @Test
    fun `added lines carry their mark, a stretch over a gap gets a head per run`() {
        assertEquals("+9", ReviewComment.of("s", "S", file, 3, 3, "x").rangeLabel)
        assertEquals("-41", ReviewComment.of("s", "S", file, 6, 6, "x").rangeLabel)
        val over = ReviewComment.of("s", "S", file, 4, 6, "x")
        assertEquals("10 to 41", over.rangeLabel)
        assertEquals("@@ -9,1 +10,1 @@\n const c = 3;\n@@ -40,2 +41,1 @@\n keep();\n-drop();", over.diff)
    }

    @Test
    fun `an added line alone names the old line before it`() {
        val line = ReviewComment.excerptLine(file, 3)
        assertEquals(ExcerptLine(LineKind.Added, null, 9, 9, 9, "const b = 2;"), line)
        assertEquals("@@ -8,0 +9,1 @@\n+const b = 2;", ReviewComment.excerpt(listOf(line)))
    }

    @Test
    fun `hidden files have no rows, the others keep theirs`() {
        val two = PatchReader.read(
            """
            diff --git a/a.kt b/a.kt
            --- a/a.kt
            +++ b/a.kt
            @@ -1 +1 @@
            -a
            +b
            diff --git a/b.kt b/b.kt
            --- a/b.kt
            +++ b/b.kt
            @@ -1 +1 @@
            -c
            +d
            diff --git a/c.kt b/c.kt
            --- a/c.kt
            +++ b/c.kt
            @@ -1 +1 @@
            -e
            +f

            """.trimIndent(),
        )
        val rows = Rows.of(two).hiding(setOf(0, 1))
        assertEquals(4, rows.size)
        assertEquals(Row.Head(2, true), rows[0])
        assertTrue((0 until rows.size).all { rows[it].file == 2 })
        val middle = Rows.of(two).hiding(setOf(1))
        assertEquals(listOf(0, 0, 0, 0, 2, 2, 2, 2), (0 until middle.size).map { middle[it].file })
        assertEquals(Rows.of(two).size, middle.hiding(emptySet()).size)
    }
}
