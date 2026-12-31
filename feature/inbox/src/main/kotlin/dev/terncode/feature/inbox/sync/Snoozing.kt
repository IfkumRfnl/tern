// Ported from T3 Code packages/client-runtime/src/state/threadSettled.ts (hasQueuedTurnStart, QUEUED_TURN_START_GRACE_MS)
// and apps/mobile/src/features/threads/threadListV2.ts (resolveThreadListV2WokeAt, threadWokeAt) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.inbox.sync

import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.ShellThread
import kotlin.math.abs

/** When a thread may be put away, and when it came back. Pure. */
internal object Snoozing {
    /**
     * T3 `hasQueuedTurnStart`: the run is about to start, or the user's last message is under two minutes old (either way,
     * since its clock may be another device's) and no run began after it.
     */
    fun hasQueuedTurnStart(t: ShellThread, now: Long): Boolean {
        if (ShellRows.statusOf(t) in STARTING) return true
        // Nothing starts any more (T3 faf6f8866).
        if (t.status == RunStatus.Failed) return false
        val messageAt = ShellRows.millis(t.latestUserMessageAt)
        if (messageAt == 0L || abs(now - messageAt) > QUEUED_TURN_START_GRACE_MS) return false
        val run = listOf(t.latestRunRequestedAt, t.latestRunStartedAt, t.latestRunCompletedAt)
        return run.all { it == null || ShellRows.millis(it) < messageAt }
    }

    /**
     * T3 `resolveThreadListV2WokeAt`: when a snooze that is over ended, while the user has not visited the thread since
     * (a visit never made, or one that cannot be read, is before). Null for a settled thread and one still snoozed. A hand
     * raised early never shows as Woke here: the row then says what it raised.
     */
    fun wokeAt(t: ShellThread, now: Long): Long? {
        if (t.settledOverride == "settled") return null
        val until = ShellRows.millis(t.snoozedUntil)
        if (until == 0L || until > now) return null
        val visited = ShellRows.millis(t.lastVisitedAt)
        return until.takeIf { visited == 0L || visited < it }
    }

    /** T3 `QUEUED_TURN_START_GRACE_MS`. */
    const val QUEUED_TURN_START_GRACE_MS = 2 * 60 * 1_000L
    private val STARTING = setOf(RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting)
}
