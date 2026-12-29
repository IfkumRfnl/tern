// Ported from T3 Code packages/shared/src/orchestrationV2ThreadError.ts (usageLimitNoticeResetAt),
// packages/client-runtime/src/state/threadExecution.ts (limitRecoveryOwnsSnooze, threadLimitNoticeResetAt) and
// apps/mobile/src/features/threads/UsageLimitRecoveryCard.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.ShellThread

/**
 * What a run that a usage limit ended waits for, at one moment. The machine itself goes on at [resetAt] once [resumes] is
 * set, whether or not a phone is there; this only tells and arms it. Times in ms, 0 is none.
 */
internal class LimitNotice(
    /** As the machine wrote it: an order must name the same. */
    val resetAt: String?,
    /** The reset is after the end of the run, so there is something to wait for. */
    val canSchedule: Boolean,
    /** Armed: the machine goes on by itself. */
    val resumes: Boolean,
    /** The limit holds the snooze: the card has its Wake now. */
    val snoozed: Boolean,
    /** The reset is behind. */
    val passed: Boolean,
    /** When it goes on or resets, for the words: a longer snooze holds an armed run back. */
    val shownAt: Long,
    /** The machine tries again on its own time, the provider having given none, and that time has come. */
    val retrying: Boolean,
    /** When any of this is next another; 0: not by the clock. */
    val nextChange: Long,
) {
    companion object {
        /** Null: no usage limit ended the latest run. */
        fun of(t: ShellThread, now: Long): LimitNotice? {
            if (t.status != RunStatus.Failed || t.lastErrorClass != "usage_limit" && t.lastErrorCode !in LimitWords.CHATGPT) return null
            val run = t.latestRunId ?: return null
            val stopped = ShellRows.millis(t.latestRunCompletedAt ?: t.latestRunRequestedAt ?: t.updatedAt)
            val snooze = ShellRows.millis(t.snoozedUntil)
            val recovery = t.limitRecovery?.let { runCatching { it.parse() }.getOrNull() }
            val mine = recovery.text("runId") == run
            val auto = mine && recovery.flag("autoResume")
            val given = t.usageLimitResetAt
            val retry = recovery.text("resetAt").takeIf { mine }
            val retryMs = ShellRows.millis(retry)
            // The provider's reset when it is later than the end of the run; else the machine's own retry, while it is armed.
            val armed = auto || recovery.flag("snooze") && mine && snooze == retryMs && retryMs > now
            val at = if (ShellRows.millis(given) > stopped || !(armed && retryMs > stopped)) given else retry
            val atMs = ShellRows.millis(at)
            val can = t.settledOverride != "settled" && atMs > stopped
            val scheduled = can && auto && retry == at
            val shown = if (scheduled && snooze > atMs) snooze else atMs
            val passed = atMs in 1..now
            return LimitNotice(
                resetAt = at,
                canSchedule = can,
                resumes = scheduled,
                snoozed = !passed && atMs > 0 && mine && recovery.flag("snooze") && retry == at && snooze == atMs,
                passed = passed,
                shownAt = if (scheduled && shown > now) shown else atMs,
                retrying = at != given && shown in 1..now,
                nextChange = listOf(atMs, shown, snooze).filter { it > now }.minOrNull() ?: 0,
            )
        }
    }
}
