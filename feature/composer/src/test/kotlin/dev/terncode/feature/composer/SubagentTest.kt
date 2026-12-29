// The duration cases are ported from T3 Code packages/shared/src/orchestrationTiming.test.ts at 2fe9f932 (MIT, see NOTICE);
// the status words follow threadExecution.ts formatProviderSubagentStatus.
package dev.terncode.feature.composer

import dev.terncode.feature.composer.model.SubagentBar
import dev.terncode.feature.composer.model.durationWords
import dev.terncode.feature.composer.model.subagentStatusWords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SubagentTest {
    @Test
    fun `durations read as T3 writes them`() {
        assertEquals("12m 16s", durationWords(736_000))
        assertEquals("1h 1m 0s", durationWords(3_660_000))
        assertEquals("850ms", durationWords(850))
        assertEquals("4.2s", durationWords(4_200))
        assertEquals("4s", durationWords(4_000))
        assertEquals("59s", durationWords(59_400))
        assertEquals("1m 0s", durationWords(59_600))
        assertEquals("2h 5s", durationWords(7_205_000))
        assertEquals("2h", durationWords(7_200_000))
    }

    @Test
    fun `a subagent says how it stands and for how long`() {
        val start = 1_000_000L
        assertEquals("Starting", subagentStatusWords(SubagentBar(null, null, null, "p"), start))
        assertEquals("Working 1m 5s", subagentStatusWords(SubagentBar("running", start, null, "p"), start + 65_400))
        assertEquals("Working 1s", subagentStatusWords(SubagentBar("pending", start, null, "p"), start + 10))
        assertEquals("Completed in 12s", subagentStatusWords(SubagentBar("completed", start, start + 12_000, "p"), start + 99_000))
        assertEquals("Completed", subagentStatusWords(SubagentBar("completed", start, null, "p"), start + 99_000))
        assertEquals("Failed", subagentStatusWords(SubagentBar("failed", start, start + 5_000, "p"), start + 99_000))
        assertEquals("Cancelled", subagentStatusWords(SubagentBar("rolled_back", start, start + 5_000, "p"), start))
    }
}
