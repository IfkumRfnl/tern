// Ported from T3 Code packages/client-runtime/src/state/threads.ts (loadEarlier) at 58a4e59, the paging at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.HistoryPage
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.HistoryView
import dev.terncode.sync.SyncHttp

sealed interface HistoryResult {
    data object Loaded : HistoryResult

    data object Nothing : HistoryResult

    data object Busy : HistoryResult

    class Failed(val message: String) : HistoryResult
}

/** Loads older rows, or the work behind a row, page by page. Events go on arriving meanwhile. */
internal class HistoryLoader(private val threadId: String, private val core: ThreadCore, private val http: SyncHttp, private val isOver: () -> Boolean) {
    /** [through] is an entry (an item or a message) to reach; without it a tap goes back to the user's message before. */
    fun loadEarlier(through: String?, done: (HistoryResult) -> Unit) {
        val state = core.state
        val cursor = state.history.historyCursor
        when {
            isOver() || state.status == ThreadStatus.Deleted || state.data == null || cursor == null || !state.history.hasMoreHistory -> done(HistoryResult.Nothing)
            state.history.loading -> done(HistoryResult.Busy)
            else -> {
                core.setHistory(state.history.copy(loading = true, error = null))
                core.publish()
                Load(null, through, cursor, done).next()
            }
        }
    }

    fun loadWork(anchorId: String, done: (HistoryResult) -> Unit) {
        val cursor = workCursor(anchorId)
        if (isOver() || core.state.status == ThreadStatus.Deleted || cursor == null) done(HistoryResult.Nothing) else Load(anchorId, null, cursor, done).next()
    }

    private fun workCursor(anchorId: String): String? = core.state.data?.rows?.firstOrNull { it.sourceItemId == anchorId }?.item?.deferredWork?.cursor

    /**
     * T3's `runLoad` (threads.ts at 2fe9f932): one tap goes on page by page while [HistoryBudget] says so. A jump to [through]
     * holds its pages back until one holds the entry, and shows them together, so that the list lands on it in one step.
     */
    private inner class Load(private val anchorId: String?, private val through: String?, private var cursor: String, private val done: (HistoryResult) -> Unit) {
        private val jumping = anchorId == null && through != null
        private val view = if (anchorId != null) HistoryView.Work else HistoryView.Full
        private var budget = HistoryBudget.EMPTY

        /** Where the pages not shown yet were asked from. */
        private var fetching = cursor
        private val held = ArrayList<HistoryPage>()

        fun next() = http.history(HistoryRequest(threadId, fetching, anchorId ?: through, view)) { loaded ->
            when {
                // The session was left: nobody is shown anything of it any more.
                isOver() -> done(HistoryResult.Nothing)
                loaded is HistoryLoad.Failed -> fail(loaded.message)
                loaded is HistoryLoad.Page -> accept(loaded.page)
            }
        }

        private fun accept(page: HistoryPage) {
            val nextBudget = if (anchorId != null || jumping) null else budget.next(page)
            val goOn = when {
                anchorId != null -> page.nextCursor != null
                else -> !page.detached && page.hasMoreHistory && (if (jumping) page.items.none { reaches(it.item) } else nextBudget != null)
            }
            if (goOn && (page.nextCursor == null || page.nextCursor == fetching)) return fail(if (anchorId == null) NOT_ADVANCED else WORK_NOT_ADVANCED)
            held += page
            if (jumping && goOn) {
                fetching = checkNotNull(page.nextCursor)
                return next()
            }
            if (!show(goOn)) return
            if (!goOn) return done(HistoryResult.Loaded)
            if (nextBudget != null) budget = nextBudget
            cursor = checkNotNull(page.nextCursor)
            fetching = cursor
            next()
        }

        /** The pages held, into the thread. False: the load ended. */
        private fun show(goOn: Boolean): Boolean {
            val pages = held.toList().also { held.clear() }
            val state = core.state
            if (!isCurrent()) {
                done(stale())
                return false
            }
            var data = state.data
            if (data == null || state.status == ThreadStatus.Deleted) {
                core.setHistory(ThreadHistory.EMPTY)
                core.publish()
                done(HistoryResult.Nothing)
                return false
            }
            var history = state.history
            for (page in pages) {
                data = HistoryMerge.merge(checkNotNull(data), page, anchorId?.let { WorkPage(it, page.nextCursor) })
                history = if (anchorId == null) history.afterPage(page).copy(loading = goOn) else history.copy(expanded = true)
            }
            core.replaceData(checkNotNull(data), history, if (anchorId == null && core.awaitingCompletion) ThreadStatus.Synchronizing else state.status)
            core.publish()
            if (isOver()) done(HistoryResult.Nothing)
            return !isOver()
        }

        private fun reaches(item: TurnItem) = item.id == through || (item is UserMessageItem && item.messageId == through) ||
            (item is AssistantMessageItem && item.messageId == through)

        private fun isCurrent() = if (anchorId == null) core.state.history.historyCursor == cursor else workCursor(anchorId) == cursor

        private fun stale(): HistoryResult =
            if (anchorId != null && workCursor(anchorId) != null) HistoryResult.Failed(WORK_CHANGED) else HistoryResult.Nothing

        private fun fail(message: String) {
            if (!isCurrent()) return done(stale())
            if (anchorId == null) {
                core.setHistory(core.state.history.copy(loading = false, error = message))
                core.publish()
            }
            done(HistoryResult.Failed(message))
        }
    }

    private companion object {
        const val NOT_ADVANCED = "History did not advance."
        const val WORK_NOT_ADVANCED = "Work history did not advance."
        const val WORK_CHANGED = "Work history changed. Retry loading it."
    }
}
