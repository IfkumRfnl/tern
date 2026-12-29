package dev.terncode.feature.inbox.list

import android.util.Log
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.ThreadGroups

/**
 * What the list shows. New states are taken over at once, unless a finger is on the list: then nothing may move under
 * it, and the last state that came is taken over when it lifts. Outlives the composition.
 *
 * A finger that comes down just after rows moved was aimed at where they were: its tap opens nothing ([aimed]). It happened
 * right after opening, when the live list took over from the stored one (2026-12-02).
 */
@Stable
class InboxListState(
    first: InboxState,
    val scroll: LazyListState,
    /** Snoozed and Settled open, as the user left them (T3 keeps both shelves). */
    snoozedOpen: Boolean = false,
    settledOpen: Boolean = false,
    /** Thread groups the user folded or opened. */
    groupsToggled: Set<String> = emptySet(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var latest = first
    private var waiting = false
    private var finger = false
    private var movedAt = Long.MIN_VALUE / 2
    private var downAt = 0L

    /** For what stands outside the list and may change at any time. */
    var state by mutableStateOf(first)
        private set
    private var foldsNow by mutableStateOf(Folds(snoozed = snoozedOpen, settled = settledOpen, working = first.workingOpen, groups = groupsToggled))
    internal val folds: Folds get() = foldsNow
    internal var items: List<InboxItem> by mutableStateOf(presentInbox(first.sections, foldsNow, first.unsent))
        private set

    /** Counts up when a row with buttons moved or changed: the buttons wait again. */
    internal var guardRound by mutableIntStateOf(0)
        private set

    /** Counts up when the list has gone deaf: it is made anew, at the same place. */
    internal var remade by mutableIntStateOf(0)
        private set

    /**
     * A finger went [dy] up or down the list and lifted; [index] and [offset] are where the list stood before. A list that
     * could have moved and did not takes no more drags, and never would again (2026-12-29, after a notice above it was hidden).
     */
    internal fun dragged(dy: Float, index: Int, offset: Int) {
        val could = if (dy > 0f) scroll.canScrollBackward else scroll.canScrollForward
        if (!could || scroll.isScrollInProgress || scroll.firstVisibleItemIndex != index || scroll.firstVisibleItemScrollOffset != offset) return
        Log.w("tern", "list: took no drag, made anew")
        remade++
    }

    fun offer(next: InboxState) {
        state = next
        if (next.sections !== latest.sections || next.unsent != latest.unsent) {
            latest = next
            settle(presentInbox(next.sections, foldsNow, next.unsent))
        }
    }

    /** Tells whether a finger is on the list. */
    internal fun touched(down: Boolean) {
        if (down && !finger) downAt = clock()
        finger = down
    }

    /** Whether the finger of this tap came down on rows that had stood still for a moment. */
    internal fun aimed(): Boolean = downAt - movedAt !in 0 until AIM_MS

    /** After a finger has lifted and what it pressed has been told. */
    internal fun lifted() {
        if (finger || !waiting) return
        waiting = false
        take(presentInbox(latest.sections, foldsNow, latest.unsent))
    }

    private fun settle(next: List<InboxItem>) {
        if (finger && !staysPut(items, next)) {
            waiting = true
            return
        }
        waiting = false
        take(next)
    }

    private fun take(next: List<InboxItem>) {
        if (movesAnswers(items, next)) guardRound++
        if (!staysPut(items, next)) movedAt = clock()
        // A row that arrives above the first one pushes the list down, as long as the list is at its top.
        val top = scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0
        if (top && next.firstOrNull()?.key != items.firstOrNull()?.key) scroll.requestScrollToItem(0)
        items = next
    }

    /** The user's own action: takes effect whatever the finger does. */
    private fun fold(next: Folds) {
        foldsNow = next
        take(presentInbox(latest.sections, next, latest.unsent))
    }

    /** Where an opened fold is, and the room above it in dp. Null when it has been shut. */
    internal class FoldAt(val index: Int, val gap: Int)

    internal fun toggle(bucket: Bucket): FoldAt? {
        fold(foldsNow.toggle(bucket))
        if (!foldsNow.isOpen(bucket)) return null
        val at = items.indexOfFirst { it is InboxItem.Fold && it.bucket == bucket }
        return (items.getOrNull(at) as? InboxItem.Fold)?.let { FoldAt(at, if (it.gap) 12 else 0) }
    }

    /** Folds a thread group or opens it; gives what is to be kept. */
    internal fun toggleGroup(head: GroupHead): Set<String> {
        fold(foldsNow.copy(groups = ThreadGroups.toggleFold(foldsNow.groups, head.bucket, head.group.id)))
        return foldsNow.groups
    }

    internal fun isOpen(bucket: Bucket) = foldsNow.isOpen(bucket)

    internal fun showMore() = fold(foldsNow.copy(settledShown = foldsNow.settledShown + Folds.MORE))

    /** All settled threads that are on the phone are listed. */
    internal val settledAll: Boolean
        get() = foldsNow.settledShown >= (latest.sections.firstOrNull { it.bucket == Bucket.Settled }?.rows?.size ?: 0)

    internal companion object {
        /** Seeing a row move and taking the finger back takes longer than this; the move itself is over by then. */
        const val AIM_MS = 400L
    }
}
