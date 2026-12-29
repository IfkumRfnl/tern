// Ported from T3 Code packages/shared/src/paletteSearch.ts (rankMessageMatches, isMessageWordMatch) and
// packages/client-runtime/src/state/threadSearch.ts (nextShownOrder, THREAD_SEARCH_SETTLE_MS) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.search

import dev.terncode.feature.inbox.model.HitRank
import kotlin.math.log2

/** The order of the threads found by their messages. One per search, of its thread. */
internal class MessageRanks {
    class Ranked(val result: ThreadResult, val rank: HitRank, private val use: Double) {
        /** Words as typed, then whole words and their starts, then what is only inside a word. */
        val tier: Int = if (rank.quality >= 1.25) 2 else if (rank.quality >= WORD_START) 1 else 0

        /** A thread that keeps using the word outweighs a passing mention; what the user wrote counts more. */
        val score: Double = (1 + log2(1.0 + rank.hits)) * use * if (rank.byUser) 1.35 else 1.0
        var leads: Boolean = false
            internal set
    }

    private var query = ""
    private var since = 0L
    private var order: List<String> = emptyList()
    private var lead: String? = null

    /**
     * Best first. Once the first answers have stood for a moment they hold their places, and those of a slower machine come
     * under them: a row does not move from under a finger.
     */
    fun order(query: String, found: List<Ranked>, now: Long): List<Ranked> {
        if (query != this.query || order.isEmpty()) {
            this.query = query
            since = now
            order = emptyList()
            lead = null
        }
        val best = found.sortedWith(Best)
        val settled = order.isNotEmpty() && now - since > SETTLE_MS
        val shown = if (!settled) best else {
            val place = order.withIndex().associate { (i, key) -> key to i }
            best.sortedBy { place[it.result.key] ?: Int.MAX_VALUE }
        }
        if (!settled) lead = shown.firstOrNull()?.takeIf { it.rank.quality >= WORD_START }?.result?.key
        order = shown.map { it.result.key }
        shown.firstOrNull()?.let { it.leads = it.result.key == lead }
        return shown
    }

    private companion object {
        const val WORD_START = 0.8
        const val SETTLE_MS = 250L
        val Best = compareByDescending<Ranked> { it.tier }.thenByDescending { it.rank.quality }.thenByDescending { it.score }.thenByDescending { it.rank.sentAt }
    }
}
