// The first three cases are ported from T3 Code apps/mobile/src/features/threads/use-composer-command-menu.test.ts
// (detectComposerMenuTrigger) at 2fe9f932 (MIT, see NOTICE); the rest state the fence rules of composerContextReferences.ts.
package dev.terncode.feature.composer

import dev.terncode.feature.composer.search.TriggerKind
import dev.terncode.feature.composer.search.isInsideMarkdownCode
import dev.terncode.feature.composer.search.menuTrigger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkdownCodeTest {
    @Test
    fun `no menu opens inside code`() {
        assertNull(menuTrigger("`see #4 more`", 7))
        val open = menuTrigger("see #4 more", 6)
        assertEquals(TriggerKind.PullRequest, open?.kind)
        assertEquals("4", open?.query)
        assertNull(menuTrigger("```c\n#4", 7))
    }

    @Test
    fun `a closed fence ends, an unclosed one runs on to the caret`() {
        val closed = "```\ncode\n```\n@he"
        assertFalse(isInsideMarkdownCode(closed, closed.length))
        assertTrue(isInsideMarkdownCode("~~~\n/sl", 7))
        assertTrue(isInsideMarkdownCode("```\nx\n", 6))
        assertFalse(isInsideMarkdownCode("``` not a fence `x` /a", 22))
    }

    @Test
    fun `a code span needs the same number of backticks to close`() {
        assertTrue(isInsideMarkdownCode("``a ` #4``", 7))
        assertFalse(isInsideMarkdownCode("`a #4", 5))
        assertFalse(isInsideMarkdownCode("`a` #4", 6))
    }
}
