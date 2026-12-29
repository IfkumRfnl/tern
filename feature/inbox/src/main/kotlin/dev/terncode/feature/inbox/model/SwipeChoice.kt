// Ported from T3 Code packages/client-runtime/src/state/threadListLayout.ts (THREAD_SWIPE_ACTIONS, changeThreadSwipe,
// resolveThreadSwipeButtons) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable

/** What a swiped thread row can offer. [word] stands under its button, [label] in the settings. */
enum class SwipeAct(val wire: String, val label: String) {
    Settle("settle", "Settle"), Pin("pin", "Pin"), Copy("copy-thread", "Copy thread"), Unread("mark-unread", "Mark unread"), Snooze("snooze", "Snooze"),
}

/** [full] is the first button and what a full swipe does; [second] the one beside it. Never the same. */
@Immutable
data class SwipeChoice(val full: SwipeAct = SwipeAct.Settle, val second: SwipeAct = SwipeAct.Snooze) {
    /** The one that was second changes places with the first. */
    fun full(act: SwipeAct): SwipeChoice = SwipeChoice(act, if (act == second) full else second)

    fun second(act: SwipeAct): SwipeChoice = if (act == full) this else copy(second = act)

    fun code(): String = "${full.wire}/${second.wire}"

    /**
     * What [row] offers: the first button, null when it has none (then the second is there to be tapped, and a full swipe
     * does nothing), and the second. A snoozed row wakes, whatever was chosen.
     */
    fun of(row: InboxRow): Pair<SwipeAct?, SwipeAct?> {
        if (row.bucket == Bucket.Snoozed) return SwipeAct.Settle to null
        fun can(act: SwipeAct) = act.takeIf {
            when (it) {
                SwipeAct.Snooze -> row.canSnooze
                SwipeAct.Unread -> row.marks.canMarkUnread && !row.place.unread
                else -> true
            }
        }
        return can(full) to can(second)
    }

    companion object {
        fun of(code: String?): SwipeChoice {
            val (a, b) = code?.split('/')?.map { w -> SwipeAct.entries.firstOrNull { it.wire == w } }?.takeIf { it.size == 2 } ?: return SwipeChoice()
            return if (a == null || b == null || a == b) SwipeChoice() else SwipeChoice(a, b)
        }
    }
}
