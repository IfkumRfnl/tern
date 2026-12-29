// After T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (dispatchHistoryAutoLoad) at db11a56cf (MIT, see NOTICE).
package dev.terncode.feature.thread

import dev.terncode.feature.thread.model.HistoryAutoLoad
import dev.terncode.feature.thread.model.HistoryEdge
import dev.terncode.feature.thread.model.HistoryView
import dev.terncode.feature.thread.text.Drawn
import dev.terncode.feature.thread.view.ThreadAction

/** The hand moved the list by [delta] px (up is negative): older history comes before the top is reached ([HistoryAutoLoad]). */
internal fun ThreadModel.historyScrolled(delta: Float) {
    if (!earlier.more && history.phase == HistoryAutoLoad.Phase.Idle) return
    if (history.scrolled(delta, historyView(), historyEdge())) loadOlder()
}

/** The hand pulls down at the very top. */
internal fun ThreadModel.historyPulled() {
    if (!earlier.more) return
    if (history.pulled(historyView(), historyEdge())) loadOlder()
}

/** What is known of the history may have changed: after each list that is shown. Nothing to do while no page is asked for. */
internal fun ThreadModel.historySynced() {
    if (history.phase == HistoryAutoLoad.Phase.Idle) return
    history.synced(historyView(), historyEdge())
}

/** After a layout: a page that came is in place, and the next one may follow. */
internal fun ThreadModel.historyLaidOut() {
    if (history.phase != HistoryAutoLoad.Phase.Settling) return
    if (history.settled(historyView(), historyEdge())) loadOlder()
}

/** Not [ThreadModel.loadEarlier]: the user is already away from the end, and what is read is held in place ([ThreadModel.show]). */
private fun ThreadModel.loadOlder() = send(ThreadAction.LoadEarlier)

private fun ThreadModel.historyEdge() = HistoryEdge(earlier.more, earlier.loading, earlier.error != null, items.entries.firstOrNull()?.key)

/**
 * Where the list stands. Items above the screen are not laid out: their height is what the renderer made of them, or the
 * mean of what is on screen. Counted only as far as can matter, so a long thread costs no more than a short one.
 */
private fun ThreadModel.historyView(): HistoryView {
    val info = list.layoutInfo
    val room = (info.viewportSize.height - info.beforeContentPadding).toFloat()
    val visible = info.visibleItemsInfo
    val now = System.nanoTime()
    val held = jump.target != null
    if (visible.isEmpty() || room <= 0f) return HistoryView(0f, room, Float.MAX_VALUE, now, held)
    val mean = visible.sumOf { it.size }.toFloat() / visible.size
    val enough = maxOf(room * 3f, 2_400f) + room
    var above = list.firstVisibleItemScrollOffset.toFloat()
    var i = list.firstVisibleItemIndex - 1
    val blocks = items
    while (i >= 0 && above <= enough) {
        above += (if (i < blocks.size) (blocks[i].drawn as? Drawn)?.height?.toFloat() else null) ?: mean
        i--
    }
    val left = leftPixels()
    val farthest = if (above > enough || left == Float.MAX_VALUE) Float.MAX_VALUE else above + left
    return HistoryView(above, room, farthest, now, held)
}
