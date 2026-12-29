// The citation case follows T3 Code packages/shared/src/assistantCitations.ts (formatAssistantCitationHref) and the
// instructions rule lib/enrichedLinkPresentation.ts (enrichedSkillInstructionsPath) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.shell

import dev.terncode.feature.composer.model.Skill
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChipsTest {
    @Test
    fun `a context chip names its record`() {
        assertEquals("abc_1-2", Chips.contextId("t3-context://v1/pull-request/abc_1-2"))
        assertNull(Chips.contextId("t3-context://v1/pull-request"))
        assertNull(Chips.contextId("https://example.invalid/x"))
    }

    @Test
    fun `a quote reads as T3 writes it`() {
        val href = "t3-citation://v1/env%201/thread-1/msg-1?text=Use+the+%22queue%22&start=0&end=15&prefix=&suffix=&comment=why%3F"
        assertEquals(Citation("env 1", "thread-1", "msg-1", "Use the \"queue\"", "why?"), Chips.citation(href))
        assertNull(Chips.citation("t3-citation://v1/env/thread?text=x"))
        assertNull(Chips.citation("t3-citation://v1/env/thread/msg?start=0"))
    }

    @Test
    fun `instructions open only from a path on the machine`() {
        assertEquals("/home/u/.claude/skills/x/SKILL.md", Chips.instructionsPath(Skill("x", path = "/home/u/.claude/skills/x/SKILL.md")))
        assertNull(Chips.instructionsPath(Skill("x", path = "https://example.invalid/SKILL.md")))
        assertNull(Chips.instructionsPath(Skill("x")))
    }
}
