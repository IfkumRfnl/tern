package dev.terncode.feature.inbox.model

/**
 * Rows into sections, sorted. Higher sort key first, as the index of PLAN.md 2.14; Recent has its pinned rows on top.
 * Rows of [hidden] machines are left out. [older] adds what the server has but has not sent (settled threads).
 * Equal keys are ordered by the thread's id in plain order, as T3's server pages them.
 */
fun buildSections(rows: Collection<InboxRow>, hidden: Set<String> = emptySet(), older: Int = 0, settledFrom: Long = 0): List<InboxSection> {
    val shown = if (hidden.isEmpty()) rows else rows.filter { it.key.environmentId !in hidden }
    val by = shown.groupBy { it.bucket }
    return LISTED.mapNotNull { bucket ->
        val sorted = by[bucket].orEmpty().sortedWith(if (bucket == Bucket.Recent) RecentOrder else RowOrder)
        val total = sorted.size + if (bucket == Bucket.Settled) older else 0
        // Below it a machine has threads that are not here: a row there could come to stand under one that is loaded later.
        val listed = if (bucket == Bucket.Settled && settledFrom > 0) sorted.filter { it.place.sortKey >= settledFrom } else sorted
        if (total == 0) null else InboxSection(bucket, listed, total)
    }
}

/** As the user wants them (2026-12-01): what works needs nobody, so it stands below what is there to be looked at. */
private val LISTED = listOf(Bucket.NeedsYou, Bucket.Recent, Bucket.Working, Bucket.Snoozed, Bucket.Settled)

private val RowOrder: Comparator<InboxRow> =
    compareByDescending<InboxRow> { it.place.sortKey }.thenBy { it.key.threadId }.thenBy { it.key.environmentId }

/** The pinned rows, then the captains (T3 threadList.ts `captainsFirst`), then the rest. */
internal val PlaceOrder: Comparator<InboxRow> = compareBy { if (it.place.pinned) 0 else if (it.marks.captain != null) 1 else 2 }

private val RecentOrder: Comparator<InboxRow> = PlaceOrder.then(RowOrder)

/** Recent with the rows at work in it, which go by when they were last written to. */
internal val FoldedOrder: Comparator<InboxRow> =
    PlaceOrder.thenByDescending { if (it.bucket == Bucket.Working) it.time.activityAt else it.place.sortKey }.thenBy { it.key.threadId }

/**
 * The sort key of a bucket. Needs you, Recent and Settled: latest first. Working: the longest-running first, so a thread
 * that starts never moves the ones above it. Snoozed: the next to wake first.
 */
fun sortKey(bucket: Bucket, time: RowTime, settledAt: Long = 0): Long = when (bucket) {
    Bucket.Working -> -time.workingSince
    Bucket.Snoozed -> -time.snoozedUntil
    Bucket.Settled -> if (settledAt > 0) settledAt else time.activityAt
    Bucket.NeedsYou, Bucket.Recent -> time.activityAt
}
