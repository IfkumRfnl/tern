package dev.terncode.feature.inbox

import dev.terncode.feature.inbox.model.HitRank
import dev.terncode.feature.inbox.search.MessageRanks
import dev.terncode.feature.inbox.search.ThreadResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T3's rankMessageMatches and nextShownOrder (paletteSearch.ts, threadSearch.ts at bd8b92385). */
class MessageRanksTest {
    private fun hit(id: String, quality: Double, hits: Int = 1) = MessageRanks.Ranked(ThreadResult(testRow(id)), HitRank(quality, hits), 1.0)

    private fun List<MessageRanks.Ranked>.ids() = map { it.result.row.key.threadId to it.leads }

    @Test
    fun `the words as typed lead, and a late better match does not move what stands`() {
        val ranks = MessageRanks()
        val part = hit("part", 0.3, hits = 40)
        val word = hit("word", 1.0)
        val often = hit("often", 1.0, hits = 9)
        assertEquals(listOf("often" to true, "word" to false, "part" to false), ranks.order("q", listOf(part, word, often), 0).ids())
        val late = hit("late", 1.25)
        assertEquals(listOf("late" to true, "often" to false, "word" to false, "part" to false), ranks.order("q", listOf(part, word, often, late).map { hit(it.result.row.key.threadId, it.rank.quality, it.rank.hits) }, 100).ids())
        val later = listOf(part, word, often, late, hit("last", 1.25, hits = 9)).map { hit(it.result.row.key.threadId, it.rank.quality, it.rank.hits) }
        assertEquals(listOf("late", "often", "word", "part", "last"), ranks.order("q", later, 900).ids().map { it.first })
    }
}
