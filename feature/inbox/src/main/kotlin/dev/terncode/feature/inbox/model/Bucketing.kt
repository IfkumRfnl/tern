// Ported from T3 Code 58a4e59 (MIT, see NOTICE): the tests and their order in
// apps/mobile/src/features/threads/threadListV2.ts (resolveThreadListV2Status, resolveThreadListV2RowStatus,
// buildThreadListV2Items) and packages/client-runtime/src/state/threadSettled.ts (effectiveSnoozed,
// threadRaisedHandWhileSnoozed, canSnooze, hasUnseenRunFailure). Reduced to which section a thread is in, with the
// sections of PLAN.md 3.3.
package dev.terncode.feature.inbox.model

/** What the shell knows about a thread that decides its section (core/testing/VIEW.md). Times in ms, 0 means none. */
class ThreadFacts(
    val pending: PendingFacts = PendingFacts(),
    val run: RunFacts = RunFacts(),
    val shelf: ShelfFacts = ShelfFacts(),
    /** Archived or deleted. */
    val gone: Boolean = false,
    val lastVisitedAt: Long = 0,
    /** A captain is always at work, and its row is where the user finds everything it runs: it is never put among the working. */
    val isCaptain: Boolean = false,
)

/** What waits for the user: an approval (also a subagent's), a question asked at [questionAt], messages of guests. */
class PendingFacts(val approval: Boolean = false, val question: Boolean = false, val questionAt: Long = 0, val guests: Int = 0) {
    val any: Boolean get() = approval || question || guests > 0
}

/** [active]: preparing, queued, starting, running, waiting, or idle between background work. */
class RunFacts(val active: Boolean = false, val failed: Boolean = false, val limited: Boolean = false, val failedAt: Long = 0)

class ShelfFacts(val settled: Boolean = false, val snoozedAt: Long = 0, val snoozedUntil: Long = 0)

/** Null for a thread that is not listed. */
fun bucketOf(t: ThreadFacts, now: Long): Bucket? = when {
    t.gone -> null
    t.shelf.snoozedUntil > now && !raisedHand(t) -> Bucket.Snoozed
    t.shelf.settled -> Bucket.Settled
    t.pending.any -> Bucket.NeedsYou
    t.run.active && !t.isCaptain -> Bucket.Working
    t.run.limited || unseenFailure(t) -> Bucket.NeedsYou
    else -> Bucket.Recent
}

/** Only a request or a fresh failure ends a snooze early. A question that was there before means "ask me later". */
private fun raisedHand(t: ThreadFacts): Boolean {
    val at = t.shelf.snoozedAt
    if (t.pending.approval || t.pending.guests > 0) return true
    if (t.pending.question && (at == 0L || t.pending.questionAt == 0L || t.pending.questionAt > at)) return true
    return t.run.failed && (at == 0L || t.run.failedAt > at)
}

/** A failure the user has already opened is an ordinary recent thread. */
private fun unseenFailure(t: ThreadFacts): Boolean =
    t.run.failed && (t.lastVisitedAt == 0L || t.run.failedAt == 0L || t.run.failedAt > t.lastVisitedAt)

/** An approval would wake the thread at once, so such a row cannot be put away; nor one [RowPlace.canSnooze] holds. */
val InboxRow.canSnooze: Boolean get() = place.canSnooze && (request == null || request.kind == RequestKind.Question)
