// Ported from T3 Code packages/client-runtime/src/state/orchestrationV2Projection.ts at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.sync.list.Chunked
import dev.terncode.sync.list.IdIndex

/**
 * The visible rows of one thread. Belongs to the sync thread. Rows have no number of their own: T3 renumbers every row
 * after an insertion, here the position is the index and all rows stay the objects they were.
 */
internal class Timeline(private val changes: ChangeLog) {
    private val index = IdIndex(TimelineRow::sourceItemId)

    /** No local row has a higher ordinal. Unknown until it is needed. */
    private var highest = UNKNOWN

    /** Every local row passed the visibility test and none has arrived another way since. */
    var isChecked = false
        private set

    fun forget() {
        index.clear()
        highest = UNKNOWN
        isChecked = false
    }

    /** The rows without those that must not show (any more). */
    fun hidden(data: ThreadData): Chunked<TimelineRow> {
        isChecked = true
        val isVisible = TurnItemVisibility.forAll(data) ?: return data.rows
        val rows = data.rows
        var kept: ArrayList<TimelineRow>? = null
        for (at in rows.indices) {
            val row = rows[at]
            if (row.visibility != Visibility.Local || isVisible(row.item)) kept?.add(row)
            else {
                if (kept == null) kept = ArrayList(rows.subList(0, at))
                changes.rowsSpliced(RowSplice(kept.size, 1, 0))
            }
        }
        if (kept == null) return rows
        index.clear()
        return Chunked.of(kept)
    }

    fun without(rows: Chunked<TimelineRow>, itemId: String): Chunked<TimelineRow> {
        if (index.find(rows, itemId) < 0) return rows
        val at = rows.indexOfFirst { it.sourceItemId == itemId }
        index.removed(itemId)
        changes.rowsSpliced(RowSplice(at, 1, 0))
        return rows.removed(at)
    }

    /** With a [window], an item that is not there and is older than the window stays out. */
    fun upserted(data: ThreadData, item: TurnItem, run: Run?, window: PartialWindow?): Chunked<TimelineRow> {
        val rows = data.rows
        val at = index.find(rows, item.id)
        val previous = if (at < 0) null else rows[at]
        if (previous != null && previous.visibility == Visibility.Local && previous.sourceThreadId == item.threadId) {
            if (previous.item === item) return rows
            if (previous.item.ordinal == item.ordinal) {
                changes.rowReplaced(at)
                return rows.with(at, previous.with(item))
            }
        }
        if (previous == null && window != null && isOutside(data, item, run, window)) return rows
        val row = TimelineRow(0, Visibility.Local, item.threadId, item.id, item)
        val rest = if (at < 0) rows else rows.removed(at).also { index.removed(item.id) }
        val to = place(rest, item)
        if (to == rest.size) index.appended(item.id, to) else index.inserted(item.id, to)
        highest = maxOf(highest, item.ordinal)
        if (at >= 0) changes.rowsSpliced(RowSplice(at, 1, 0))
        changes.rowsSpliced(RowSplice(to, 0, 1))
        return rest.inserted(to, row)
    }

    /** Before the first local row that comes later. A new item is nearly always the last: then nothing is searched. */
    private fun place(rows: Chunked<TimelineRow>, item: TurnItem): Int {
        if (highest == UNKNOWN) {
            highest = Long.MIN_VALUE + 1
            for (row in rows) if (row.visibility == Visibility.Local) highest = maxOf(highest, row.item.ordinal)
        }
        if (item.ordinal > highest) return rows.size
        for (at in rows.indices) {
            val row = rows[at]
            if (row.visibility != Visibility.Local) continue
            val later = row.item.ordinal > item.ordinal || (row.item.ordinal == item.ordinal && LocaleOrder.compare(row.item.id, item.id) > 0)
            if (later) return at
        }
        return rows.size
    }

    /** Whether an item that is not loaded belongs to history that is not loaded either. */
    fun isOutside(data: ThreadData, item: TurnItem, run: Run?, window: PartialWindow): Boolean {
        if (index.find(data.rows, item.id) >= 0) return false
        if (item.runId == null) return isBelow(data, item, window)
        // A queued run keeps the ordinal it got when queued, so a later steer can raise the watermark past it. Items of a
        // run that has not finished are new.
        if (run != null && run.status in UNFINISHED) return false
        if (data.rows.any { it.visibility == Visibility.Local && it.item.runId == item.runId && it.item.ordinal <= item.ordinal }) return false
        return isBelow(data, item, window)
    }

    private fun isBelow(data: ThreadData, item: TurnItem, window: PartialWindow): Boolean {
        if (window.latestLocalTurnOrdinal != null && item.ordinal <= window.latestLocalTurnOrdinal) return true
        var oldest = Long.MAX_VALUE
        for (row in data.rows) if (row.visibility == Visibility.Local) oldest = minOf(oldest, row.item.ordinal)
        return oldest != Long.MAX_VALUE && item.ordinal < oldest
    }

    private companion object {
        const val UNKNOWN = Long.MIN_VALUE
        val UNFINISHED = setOf(RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)
    }
}
