package dev.terncode.feature.inbox.list

import androidx.compose.runtime.Immutable
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.GroupHead
import dev.terncode.feature.inbox.model.GroupOutline
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxSection
import dev.terncode.feature.inbox.model.ThreadGroups
import dev.terncode.feature.inbox.model.UnsentTask

/** Which part of the needs-you card a row draws. */
internal enum class Slice(val first: Boolean, val last: Boolean) {
    Only(true, true),
    First(true, false),
    Middle(false, false),
    Last(false, true),
}

/** The entries of the list. Equal entries are skipped; the key says which is which when they move. */
@Immutable
internal sealed interface InboxItem {
    val key: String

    /** The threads this entry stands for: a folded group's too, which can be selected by its heading. */
    val threads: List<InboxRow> get() = when (this) {
        is Row -> listOf(row)
        is Group -> if (head.folded) head.members else emptyList()
        else -> emptyList()
    }

    @Immutable
    data class Header(val bucket: Bucket, val text: String, val count: Int?, val top: Boolean) : InboxItem {
        override val key: String get() = "header-$bucket"
    }

    /** [slice] for a row of the card, null for a flat one; [outline] for a row in a thread group. */
    @Immutable
    data class Row(val row: InboxRow, val slice: Slice? = null, val outline: GroupOutline? = null) : InboxItem {
        override val key: String get() = row.key.text
    }

    /** A thread group's heading, a row of its own above its threads, so each of them swipes alone. [slice] in the card. */
    @Immutable
    data class Group(val head: GroupHead, val slice: Slice? = null) : InboxItem {
        override val key: String get() = head.key
    }

    /** Above the threads that stand there without a name. [top]: nothing is above them. */
    data class Space(val top: Boolean) : InboxItem {
        override val key: String get() = "space"
    }

    /** Working, Snoozed and Settled: a row that opens. [gap]: the room above the first one. */
    @Immutable
    data class Fold(val bucket: Bucket, val count: Int, val open: Boolean, val gap: Boolean) : InboxItem {
        override val key: String get() = "fold-$bucket"
    }

    /** T3's "Unsent" divider, above the new threads that have not reached their machine. */
    data object UnsentHeader : InboxItem {
        override val key: String get() = "header-unsent"
    }

    @Immutable
    data class Unsent(val task: UnsentTask) : InboxItem {
        override val key: String get() = task.key
    }

    /** [more]: how many the next page brings. */
    data class LoadOlder(val more: Int) : InboxItem {
        override val key: String get() = "load-older"
    }

    data object Empty : InboxItem {
        override val key: String get() = "empty"
    }
}

/** Which sections are open and how much of Settled is listed. */
@Immutable
internal data class Folds(
    val snoozed: Boolean = false, val settled: Boolean = false, val settledShown: Int = FIRST, val working: Boolean = true,
    /** Thread groups that stand another way than their section starts them ([ThreadGroups.isFolded]). */
    val groups: Set<String> = emptySet(),
) {
    fun isOpen(bucket: Bucket): Boolean = when (bucket) {
        Bucket.Working -> working
        Bucket.Snoozed -> snoozed
        Bucket.Settled -> settled
        else -> true
    }

    fun toggle(bucket: Bucket): Folds = when (bucket) {
        Bucket.Working -> copy(working = !working)
        Bucket.Snoozed -> copy(snoozed = !snoozed)
        Bucket.Settled -> copy(settled = !settled)
        else -> this
    }

    companion object {
        // T3's first page of Settled and the ones after it.
        const val FIRST = 10
        const val MORE = 25
    }
}

/** `threadsHtml` of inbox.js, in the user's own order: sections into one flat list. T3 leads it with [unsent]. */
internal fun presentInbox(sections: List<InboxSection>, folds: Folds, unsent: List<UnsentTask> = emptyList()): List<InboxItem> {
    val out = ArrayList<InboxItem>()
    if (unsent.isNotEmpty()) {
        out += InboxItem.UnsentHeader
        unsent.forEach { out += InboxItem.Unsent(it) }
    }
    for (s in sections) when (s.bucket) {
        Bucket.NeedsYou -> if (s.rows.isNotEmpty()) {
            out += InboxItem.Header(s.bucket, "Needs you", s.total, out.isEmpty())
            val card = entries(s, s.rows.size, folds)
            card.forEachIndexed { i, item ->
                val slice = slice(i, card.size)
                out += when (item) {
                    is InboxItem.Row -> item.copy(slice = slice)
                    is InboxItem.Group -> item.copy(slice = slice)
                    else -> item
                }
            }
        }
        Bucket.Recent -> if (s.rows.isNotEmpty()) {
            out += InboxItem.Space(out.isEmpty())
            out += entries(s, s.rows.size, folds)
        }
        Bucket.Working, Bucket.Snoozed, Bucket.Settled -> Unit
    }
    if (out.isEmpty() && sections.none { it.bucket == Bucket.Working }) out += InboxItem.Empty
    var gap = out.isNotEmpty()
    for (s in sections) {
        if (s.bucket == Bucket.NeedsYou || s.bucket == Bucket.Recent || s.total == 0) continue
        fold(out, s, folds, gap)
        gap = false
    }
    return out
}

private fun fold(out: MutableList<InboxItem>, s: InboxSection, folds: Folds, gap: Boolean) {
    val open = folds.isOpen(s.bucket)
    out += InboxItem.Fold(s.bucket, s.total, open, gap)
    if (!open) return
    val shown = if (s.bucket == Bucket.Settled) minOf(folds.settledShown, s.rows.size) else s.rows.size
    out += entries(s, shown, folds)
    if (s.bucket == Bucket.Settled && s.total > folds.settledShown) out += InboxItem.LoadOlder(minOf(Folds.MORE, s.total - shown))
}

/**
 * The first [shown] rows of [s], each group's heading as a row of its own before its first. A group cut by the end of
 * what is listed ends its line there; its heading still acts on all its threads in the section. A folded one is its
 * heading alone.
 */
private fun entries(s: InboxSection, shown: Int, folds: Folds): List<InboxItem> {
    val outlines = s.outlines ?: return List(shown) { InboxItem.Row(s.rows[it]) }
    val out = ArrayList<InboxItem>(shown + 4)
    var folded = false
    for (i in 0 until shown) {
        val row = s.rows[i]
        var outline = outlines[i]
        if (outline != null) {
            val group = row.marks.group
            if (outline.heading != null && group != null) {
                var end = i
                while (end < s.rows.size - 1 && outlines[end]?.last == false) end++
                folded = ThreadGroups.isFolded(s.bucket, group.id, folds.groups)
                out += InboxItem.Group(ThreadGroups.head(s.bucket, outline, s.rows.subList(i, end + 1).toList(), folded, minOf(end + 1, shown) - i))
            }
            if (folded) continue
            outline = outline.copy(heading = null, last = outline.last || i == shown - 1, first = outline.heading != null)
        }
        out += InboxItem.Row(row, outline = outline)
    }
    return out
}

private fun slice(i: Int, n: Int): Slice = when {
    n == 1 -> Slice.Only
    i == 0 -> Slice.First
    i == n - 1 -> Slice.Last
    else -> Slice.Middle
}

/** The part of the list where a button answers a request: up to the last row that has one. */
private fun answerPart(items: List<InboxItem>): List<InboxItem> =
    items.take(items.indexOfLast { it is InboxItem.Row && it.row.request != null } + 1)

/** Whether going from [old] to [next] moves or changes a row that can be answered. Then its buttons wait again. */
internal fun movesAnswers(old: List<InboxItem>, next: List<InboxItem>): Boolean {
    val a = answerPart(old)
    val b = answerPart(next)
    return b.isNotEmpty() && (a.size != b.size || a.indices.any { !sameSpot(a[it], b[it]) })
}

/** Whether [next] may replace [old] while a finger is down: nothing moves and no request changes. */
internal fun staysPut(old: List<InboxItem>, next: List<InboxItem>): Boolean =
    old.size == next.size && old.indices.all { sameSpot(old[it], next[it]) }

private fun sameSpot(a: InboxItem, b: InboxItem): Boolean =
    a.key == b.key && (a !is InboxItem.Row || b is InboxItem.Row && a.slice == b.slice && a.outline == b.outline && a.row.request == b.row.request) &&
        (a !is InboxItem.Group || b is InboxItem.Group && a.slice == b.slice && a.head.heading == b.head.heading && a.head.folded == b.head.folded)
