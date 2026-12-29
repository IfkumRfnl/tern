// Ported from T3 Code packages/client-runtime/src/state/threadHistoryMerge.ts (nextEarlierHistoryContinuationBudget) at
// 2fe9f932 (#48561, #48720) (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.HistoryPage
import dev.terncode.protocol.model.NotificationItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem

/** What one "Load earlier" tap has fetched so far: it may go on for a few pages to reach the user's message before. */
internal data class HistoryBudget(val pages: Int = 0, val items: Int = 0, val bytes: Long = 0) {
    /**
     * Counts [page] in and returns the budget to fetch another page with, to reach the user's message before it (or, where
     * there is none earlier, a human steer, an agent's turn or a notification), or null where the tap ends here.
     */
    fun next(page: HistoryPage): HistoryBudget? {
        if (page.detached || !page.hasMoreHistory) return null
        val wantsMore = page.hasEarlierUserMessage || page.items.none { startsTurn(it.item) || isHuman(it.item) }
        if (!wantsMore) return null
        val pages = pages + 1
        val items = items + page.items.size
        if (pages >= MAX_PAGES || items >= MAX_ITEMS) return null
        val bytes = bytes + page.bytes
        if (bytes >= MAX_BYTES) return null
        return HistoryBudget(pages, items, bytes)
    }

    companion object {
        /** Per tap, to spare the phone's memory and the machine. */
        const val MAX_PAGES = 16
        const val MAX_ITEMS = 4_000
        const val MAX_BYTES = 8L * 1_048_576

        val EMPTY = HistoryBudget()

        /** Steers join a running turn; every other user message opens one. A notification is a boundary too. */
        fun startsTurn(item: TurnItem) =
            item is NotificationItem || (item is UserMessageItem && item.inputIntent != "steer" && item.inputIntent != "promoted_queued_to_steer")

        private fun isHuman(item: TurnItem) = item is UserMessageItem && item.createdBy == "user"
    }
}
