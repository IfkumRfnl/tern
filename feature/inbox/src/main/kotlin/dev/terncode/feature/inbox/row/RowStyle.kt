// The thread row's layout follows T3 Code apps/mobile/src/features/threads/thread-list-v2-items.tsx (`ThreadRowLines`,
// `ThreadRowStatus`, the slim row, `useThreadRowMetrics`) and packages/client-runtime/src/threadRowLayout.ts
// (`MOBILE_DEFAULT_STORED_LAYOUT`) at ec4afc4a9. Rows by a layout after thread-list-items.tsx (`ThreadRowLines`,
// `threadRowItemNode`) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.row

import android.content.res.Resources
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.RowLayout
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.workingDuration
import dev.terncode.feature.inbox.model.ago
import dev.terncode.feature.inbox.model.elapsed
import dev.terncode.feature.inbox.model.snoozeWake

/**
 * Everything about a row that depends on the screen and not on the theme: text styles and distances in pixels.
 * [width] is the width of the list in pixels; [picking]: the list is selecting, so rows start with a check circle.
 * Not thread-safe: the thread that warms rows up has its own.
 *
 * A thread row is T3's mobile card, its items on the lines [layout] puts them (`RowPieces.kt`). Snoozed and settled
 * threads get T3's slim row: icon, one line of title, the time. Compact rows keep the title to one line.
 */
internal class RowStyle(
    res: Resources,
    val density: Density,
    val width: Int,
    private val compact: Boolean = RowChoices.compact,
    val picking: Boolean = false,
    val layout: RowLayout = RowChoices.layout,
) {
    val inks = RowInks(res, density)
    val gutter = px(16f)
    val gap = px(12f)

    /** Search results keep the 36 dp avatar. */
    val avatar = px(if (compact) 32f else 36f)
    val textX = gutter + avatar + gap

    // T3's card (`py-2.5`, `gap-2`, lines `mt-1`) and slim row (`min-h-[44px] py-2`).
    val padY = px(if (compact) 6f else 10f)
    val slimPadY = px(8f)
    val slimMin = px(44f)
    val lineGap = px(4f)

    /** The project's icon: T3's `projectIconSize`, the title's 16 sp × 1.25. */
    val icon = px(20f)
    val iconGap = px(8f)

    /** T3's selection circle: 22 dp, 12 dp before a card's content, 8 dp before a slim row's. */
    val check = px(22f)
    private val checkRoom = if (picking) check + px(12f) else 0f
    private val slimCheckRoom = if (picking) check + px(8f) else 0f

    /** Where the icon starts. */
    fun left(slim: Boolean) = gutter + if (slim) slimCheckRoom else checkRoom

    /** Where the title starts, and the lines under it. */
    fun textLeft(slim: Boolean) = left(slim) + icon + iconGap

    // At the end of the first line, `gap-1.5`: a queued message, the pin (11 dp), then the status (13 dp icon) or time.
    val trailGap = px(6f)
    val pin = px(11f)
    val queued = px(13f)
    val statusIcon = px(13f)
    val statusGap = px(4f)

    /** The tern of a thread at work, the last of its line, and the room before it. */
    val tern = px(TERN)
    val ternGap = px(6f)

    // The line below: the machine's icon (13 dp, T3 `machineIconSize`), the pull request (12 dp), the provider (14 dp).
    val machineIcon = px(13f)
    val pullIcon = px(12f)
    val mark = px(14f)

    // T3 `providerInstanceTabMetrics`: a tab of 12 dp over the logo's edge by 4 and under it by 3, in a ring of the ground.
    val tabHeight = px(12f)
    val tabPad = px(3f)
    val tabOver = px(4f)
    val tabDrop = px(3f)
    val tabRing = px(1.5f)
    val tabRound = px(4f)
    val markGap = px(8f)
    val pullGap = px(4f)
    val diffGap = px(5f)

    val titleLines = if (compact) 1 else 2

    // A thread group (T3 `ThreadGroupRail`): its rows' titles start where the others' do; before them a line under the
    // heading's arrow, with a round elbow of 8 dp into the middle of each row.
    val groupIndent = icon + iconGap
    val groupLine = px(1f)
    val groupElbow = px(8f)
    val groupMin = px(48f)

    /** A group's heading, a row of its own: tall enough to swipe and to press (T3 `android:min-h-[48px]`). */
    val groupHead = px(48f)

    /** Where a group's line stands, from the left edge of the list. */
    val groupLineX = gutter + px(6f)

    /** The rows of a group: shaped as much narrower as they stand in. */
    fun grouped(res: Resources): RowStyle = RowStyle(res, density, width - groupIndent.toInt(), compact, picking, layout)

    /** Two styles with the same key shape a row to the same result. */
    val key: String = "$width/${density.density}/${density.fontScale}/$compact/$picking/${layout.hashCode()}"

    /** The width of the widest label a waiting row can get, so a title that wraps once keeps wrapping the same way. */
    val widestAgo = listOf("now", "59m", "23h", "29d", "12mo").maxOf { inks.ago.width(it) }

    private fun px(v: Float) = with(density) { v.dp.toPx() }

    fun isSlim(row: InboxRow) = row.bucket == Bucket.Snoozed || row.bucket == Bucket.Settled

    /** Its end is how long it has worked, and a flying tern. */
    fun flies(row: InboxRow) = row.atWork && !isSlim(row)

    /** What the end of a card says: its status, Working for a thread at work, else its time (T3 `threadRowStatusLabel`). */
    fun statusOf(row: InboxRow): RowStatus? = row.shown ?: if (row.working) RowStatus(RowStatusKind.Working, row.time.workingSince) else null

    /** For search results: the status in place of the time, as T3's thread list has it; the time when all is settled. */
    fun label(row: InboxRow, now: Long): String = row.shown?.label(now)
        ?: if (row.working) elapsed(now - row.time.workingSince) else ago(now - row.time.activityAt)

    /** What the end of a thread row says at [now]: a slim row its time, or how long until it wakes; a card its status or time. */
    fun rowLabel(row: InboxRow, now: Long): String = when {
        row.bucket == Bucket.Snoozed && row.time.snoozedUntil > 0 -> snoozeWake(row.time.snoozedUntil, now)
        isSlim(row) -> ago(now - row.time.activityAt)
        // The tern says Working; the time is enough beside it.
        else -> statusOf(row)?.let { if (it.kind == RowStatusKind.Working && it.since > 0) workingDuration(now - it.since) else it.label(now) } ?: ago(now - row.time.activityAt)
    }

    /** Search results. */
    fun clockInk(row: InboxRow): Ink = if (row.working) inks.clock else inks.time

    /** The ink of a card's end label. */
    fun endInk(row: InboxRow): Ink = if (flies(row)) inks.clock else if (!isSlim(row) && statusOf(row) != null) inks.status else inks.ago

    companion object {
        /** In dp. */
        const val TERN = 16f
    }
}
