// Ported from T3 Code packages/client-runtime/src/state/threadHistoryMerge.ts at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.ApprovalRequestItem
import dev.terncode.protocol.model.Entity
import dev.terncode.protocol.model.HistoryPage
import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserInputRequestItem
import dev.terncode.protocol.model.Visibility
import dev.terncode.sync.list.Chunked

/** Where the loaded window ends and how far it has been extended. */
data class ThreadHistory(
    val historyCursor: String? = null,
    val hasMoreHistory: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val expanded: Boolean = false,
    val latestLocalTurnOrdinal: Long? = null,
) {
    val isPartial: Boolean get() = hasMoreHistory || historyCursor != null

    internal fun window(): PartialWindow? = if (isPartial) PartialWindow(latestLocalTurnOrdinal) else null

    fun afterPage(page: HistoryPage): ThreadHistory =
        ThreadHistory(page.nextCursor, page.hasMoreHistory, loading = false, error = null, expanded = true, latestLocalTurnOrdinal)

    companion object { val EMPTY = ThreadHistory() }
}

/** The row whose collapsed work a page belongs to. */
class WorkPage(val anchorId: String, val nextCursor: String?)

internal object HistoryMerge {
    fun merge(data: ThreadData, page: HistoryPage, work: WorkPage?): ThreadData =
        MessageMerge.merge(withSubagents(withRows(data, page, work), page.subagents), page)

    /** Records of older subagents; a record already held is newer and stays. */
    private fun withSubagents(data: ThreadData, older: List<Subagent>): ThreadData {
        if (older.isEmpty()) return data
        val held = data.records.subagents
        val known = held.mapTo(HashSet()) { it.id }
        val added = older.filter { it.id !in known }
        if (added.isEmpty()) return data
        return data.with(records = data.records.with(RecordKind.Subagent, Chunked.of<Entity>(added + held)))
    }

    private fun withRows(data: ThreadData, from: HistoryPage, work: WorkPage?): ThreadData {
        val older = from.items
        if (older.isEmpty() && work == null) return data
        val merge = Merge(data, work, from.detached)
        if (work != null && merge.deferred == null) return data
        merge.read(older)
        if (merge.page.isEmpty() && work == null) return data
        val visible = merge.visible()
        if (visible.size == data.rows.size && visible.indices.all { visible[it] === data.rows[it] }) return data
        return data.withTimeline(Chunked.of(ArrayList(merge.items.values)), Chunked.of(visible))
    }

    private fun key(row: TimelineRow) = row.sourceThreadId + ":" + row.sourceItemId

    private class Merge(private val data: ThreadData, private val work: WorkPage?, private val isDetached: Boolean) {
        private val rows = data.rows
        private val start = if (work == null) -1 else rows.indexOfFirst { it.sourceItemId == work.anchorId }
        private val anchor = if (start < 0) null else rows[start]
        val deferred = anchor?.item?.deferredWork
        private val current = rows.associateBy(::key)
        private val rolledBack = data.records.runs.filter { it.status == RunStatus.RolledBack }.mapTo(HashSet()) { it.id }
        private val runs = data.records.runs.associateBy { it.id }
        val items = LinkedHashMap<String, TurnItem>().also { map -> data.items.forEach { map[it.id] = it } }
        private val pageKeys = HashSet<String>()
        val page = ArrayList<TimelineRow>()

        fun read(older: List<TimelineRow>) {
            for (row in older) if (!isOutsideWork(row)) add(row)
        }

        private fun isOutsideWork(row: TimelineRow): Boolean {
            if (anchor == null || deferred == null) return false
            return row.sourceThreadId != anchor.sourceThreadId || row.item.ordinal < anchor.item.ordinal || row.item.ordinal > deferred.lastOrdinal
        }

        private fun add(pageRow: TimelineRow) {
            val key = key(pageRow)
            if (key in pageKeys) return
            val held = current[key]
            val row = held ?: accepted(pageRow) ?: return
            pageKeys += key
            page += row
            if (isOwn(row) && row.sourceItemId !in items) items[row.sourceItemId] = row.item
        }

        private fun isOwn(row: TimelineRow) = row.visibility == Visibility.Local || row.sourceThreadId == data.thread.id

        /**
         * Hidden live items stay hidden. Snapshots also keep interrupt requests and pending request cards outside the
         * window; their page shows them. A rollback can arrive before the page of rows outside the loaded window.
         */
        private fun accepted(row: TimelineRow): TimelineRow? {
            if (!isOwn(row)) return row
            val item = items[row.sourceItemId]
            if (item != null) {
                val isCard = item is InterruptRequestItem || item is ApprovalRequestItem || item is UserInputRequestItem
                if (!isCard || !TurnItemVisibility.isVisible(item, runs[item.runId], data.records.attempts, data.items)) return null
            }
            val shown = if (item == null) row else row.with(item)
            return shown.takeIf { it.item.runId == null || it.item.runId !in rolledBack }
        }

        fun visible(): List<TimelineRow> = if (work != null && anchor != null && deferred != null) withWork(work, anchor) else if (isDetached || crosses()) placed() else interleaved()

        /** An event can bring a row back that is before the end of the page. */
        private fun crosses(): Boolean {
            val first = rows.firstOrNull() ?: return false
            val last = page.lastOrNull() ?: return false
            return first.item.ordinal < last.item.ordinal && rows.all(::isLocal) && page.all(::isLocal)
        }

        private fun isLocal(row: TimelineRow) = row.visibility == Visibility.Local && row.sourceThreadId == data.thread.id

        /** A page that can land between rows that are held goes where its ordinals say. */
        private fun placed(): List<TimelineRow> {
            val fresh = page.filter { key(it) !in current }
            val merged = ArrayList<TimelineRow>(rows.size + fresh.size)
            var next = 0
            for (row in rows) {
                while (next < fresh.size && fresh[next].item.ordinal < row.item.ordinal) merged += fresh[next++]
                merged += row
            }
            return merged.apply { addAll(fresh.subList(next, fresh.size)) }
        }

        /**
         * A page is one stretch of history: current rows before its first visible row are older than it starts, and its
         * new rows go just before the next row both lists have.
         */
        private fun interleaved(): List<TimelineRow> {
            val places = HashMap<String, Int>(rows.size * 2)
            for (at in rows.indices) places[key(rows[at])] = at
            val merged = ArrayList<TimelineRow>(rows.size + page.size)
            val pending = ArrayList<TimelineRow>()
            var next = 0
            fun currentThrough(end: Int) {
                while (next < end) rows[next++].let { if (key(it) !in pageKeys) merged += it }
            }
            for (row in page) {
                val at = places[key(row)]
                if (at == null) {
                    pending += row
                    continue
                }
                currentThrough(at + 1)
                merged += pending
                merged += row
                pending.clear()
            }
            merged += pending
            currentThrough(rows.size)
            return merged
        }

        private fun withWork(work: WorkPage, anchor: TimelineRow): List<TimelineRow> {
            val deferred = checkNotNull(deferred)
            var end = start + 1
            while (end < rows.size) {
                val row = rows[end]
                if (row.sourceThreadId != anchor.sourceThreadId || row.visibility == Visibility.Synthetic || row.item.ordinal > deferred.lastOrdinal) break
                end++
            }
            val updated = anchor.with(anchor.item.withDeferredWork(work.nextCursor?.let { deferred.copy(cursor = it) }))
            val section = page + rows.subList(start, end).filter { key(it) !in pageKeys }
            val ordered = section.map { if (it.sourceItemId == anchor.sourceItemId) updated else it }.sortedBy { it.item.ordinal }
            if (anchor.visibility == Visibility.Local) items[updated.item.id] = updated.item
            return rows.subList(0, start) + ordered + rows.subList(end, rows.size)
        }
    }
}
