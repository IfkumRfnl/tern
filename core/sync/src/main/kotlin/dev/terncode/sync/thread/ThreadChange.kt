package dev.terncode.sync.thread

/** A record that is new or another object than before. */
data class RecordRef(val kind: RecordKind, val id: String)

/** [removed] rows went at [at] and [inserted] rows are there now; everything behind moved by the difference. */
data class RowSplice(val at: Int, val removed: Int, val inserted: Int) {
    /** Where a row that was at [index] is now, or -1. */
    internal fun moved(index: Int): Int = if (index < at) index else if (index < at + removed) -1 else index - removed + inserted

    /** Whether this and [next] change rows side by side, so that one splice says the same. */
    internal fun touches(next: RowSplice) = next.at <= at + inserted && next.at + next.removed >= at

    /** One splice for both. With rows between them it says more than changed. */
    internal fun join(next: RowSplice): RowSplice {
        val start = minOf(at, next.at)
        val between = maxOf(at + inserted, next.at + next.removed) - start
        return RowSplice(start, between - inserted + removed, between - next.removed + next.inserted)
    }
}

/**
 * What differs between two states of a thread, so that no list ever has to be compared. [splices] are done one after the
 * other, each on the rows the one before left; then [replacedRows] (ascending places in the new list, none of them inserted)
 * are new objects of rows that stayed where they are. Every other row is the same object as before. [everything] stands
 * for all of it: a new snapshot.
 */
class ThreadChange internal constructor(
    val everything: Boolean,
    val thread: Boolean,
    val replacedRows: IntArray,
    val splices: List<RowSplice>,
    val records: Set<RecordRef>,
) {
    val isEmpty: Boolean get() = !everything && !thread && replacedRows.isEmpty() && splices.isEmpty() && records.isEmpty()

    /** This change and then [next] as one, for a reader that missed the state between. */
    operator fun plus(next: ThreadChange): ThreadChange {
        if (isEmpty) return next
        if (next.isEmpty) return this
        return ChangeLog().also { it.add(this); it.add(next) }.take()
    }

    companion object {
        val EMPTY = ThreadChange(false, false, IntArray(0), emptyList(), emptySet())
        val EVERYTHING = ThreadChange(true, true, IntArray(0), emptyList(), emptySet())
    }
}

/** Collects changes until somebody is told. What it holds is bounded: when there is much, it says more than changed. */
internal class ChangeLog {
    private var everything = false
    private var thread = false
    private var rows = IntArray(8)
    private var rowCount = 0
    private val splices = ArrayList<RowSplice>(2)
    private val records = LinkedHashSet<RecordRef>()

    fun everything() {
        everything = true
    }

    fun thread() {
        thread = true
    }

    fun record(kind: RecordKind, id: String) {
        if (everything) return
        if (records.size >= MANY_RECORDS) everything() else records += RecordRef(kind, id)
    }

    fun rowReplaced(at: Int) {
        if (everything) return
        for (i in 0 until rowCount) if (rows[i] == at) return
        if (rowCount == MANY_ROWS) return rowsSpliced(hull(at))
        if (rowCount == rows.size) rows = rows.copyOf(rowCount * 2)
        rows[rowCount++] = at
    }

    /** One stretch with all the rows that were replaced, and [at]. */
    private fun hull(at: Int): RowSplice {
        var first = at
        var last = at
        for (i in 0 until rowCount) {
            first = minOf(first, rows[i])
            last = maxOf(last, rows[i])
        }
        return RowSplice(first, last - first + 1, last - first + 1)
    }

    fun rowsSpliced(splice: RowSplice) {
        if (everything || (splice.removed == 0 && splice.inserted == 0)) return
        var kept = 0
        for (i in 0 until rowCount) splice.moved(rows[i]).let { if (it >= 0) rows[kept++] = it }
        rowCount = kept
        val last = splices.lastOrNull()
        when {
            last == null -> splices += splice
            last.touches(splice) || splices.size == MANY_SPLICES -> splices[splices.size - 1] = last.join(splice)
            else -> splices += splice
        }
    }

    fun add(change: ThreadChange) {
        if (change.everything) everything()
        if (change.thread) thread()
        if (everything) return
        for (splice in change.splices) rowsSpliced(splice)
        for (at in change.replacedRows) rowReplaced(at)
        for (record in change.records) record(record.kind, record.id)
    }

    fun moveTo(other: ChangeLog) {
        if (everything) other.everything()
        if (thread) other.thread()
        for (splice in splices) other.rowsSpliced(splice)
        for (i in 0 until rowCount) other.rowReplaced(rows[i])
        for (record in records) other.record(record.kind, record.id)
        clear()
    }

    fun take(): ThreadChange {
        val change = when {
            everything -> ThreadChange.EVERYTHING
            !thread && rowCount == 0 && splices.isEmpty() && records.isEmpty() -> ThreadChange.EMPTY
            else -> ThreadChange(
                false, thread, replaced(),
                if (splices.isEmpty()) emptyList() else ArrayList(splices),
                if (records.isEmpty()) emptySet() else LinkedHashSet(records),
            )
        }
        clear()
        return change
    }

    fun clear() {
        everything = false
        thread = false
        rowCount = 0
        if (splices.isNotEmpty()) splices.clear()
        if (records.isNotEmpty()) records.clear()
    }

    private fun replaced(): IntArray {
        var count = 0
        val out = IntArray(rowCount)
        for (i in 0 until rowCount) if (!isInserted(rows[i])) out[count++] = rows[i]
        return out.copyOf(count).also { it.sort() }
    }

    /** Backwards through the splices to where the row came from: out of one of them, or it was there before. */
    private fun isInserted(row: Int): Boolean {
        var at = row
        for (i in splices.indices.reversed()) {
            val splice = splices[i]
            if (at >= splice.at + splice.inserted) at += splice.removed - splice.inserted else if (at >= splice.at) return true
        }
        return false
    }

    private companion object {
        const val MANY_ROWS = 64
        const val MANY_SPLICES = 16
        const val MANY_RECORDS = 1_024
    }
}
