package dev.terncode.feature.inbox.row

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.feature.inbox.model.RowLayout
import dev.terncode.feature.inbox.model.SwipeChoice

/** What the user chose for the rows. Set by the app before the first row is shaped. */
object RowChoices {
    var compact by mutableStateOf(false)

    /** Threads at work stand in a section of their own; off, they stay among the recent ones (T3 `workingShelfEnabled`). */
    var workingSection by mutableStateOf(true)

    /** A thread group's colour stands behind its heading and rows (T3 `sidebarThreadGroupTint`). */
    var groupTint by mutableStateOf(false)

    /** The meters on top show what is used, not what is left (T3 `usageLimitsShowUsed`). */
    var limitsUsed by mutableStateOf(false)

    /** Which items a thread row shows, and where (T3 `threadRowLayout`). */
    var layout by mutableStateOf(RowLayout.DEFAULT)

    /** What a swiped row offers (T3 `threadSwipes`). */
    var swipes by mutableStateOf(SwipeChoice())
}
