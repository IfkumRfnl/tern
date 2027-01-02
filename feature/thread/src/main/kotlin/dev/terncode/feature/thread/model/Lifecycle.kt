// Ported from T3 Code apps/mobile/src/features/threads/ThreadDetailScreen.tsx (backgroundLine, lifecycleLine),
// packages/client-runtime/src/state/threadSettled.ts (threadWokeAt's timer wake, isIndefiniteSnooze, snoozeWakeLabel,
// isThreadWokeUnseen) and threadExecution.ts (presentPendingBackgroundWork, limitRecoveryOwnsSnooze) at 2fe9f932, with
// splitPendingBackgroundWork and compactBackgroundWorkLabels at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.ContextTransfer
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus

/** What a line at the end of the thread offers: T3's `runStatusAction`. */
enum class LineOrder { StopBackground, Wake, Unsettle, Dismiss }

enum class LineMark { Terminal, People, User, Alarm, Settled, Merged, Captain, CaptainAsks, CaptainSilent }

/**
 * A state of the thread that closes its feed, with its one action (`ThreadStatusLineModel`): "Running 2 commands · Stop",
 * "Snoozed, 2h left · Wake now", "Settled · Un-settle", "Woke from snooze · Dismiss". [doing]: the action's words while
 * it is on its way. An empty [action] is a line without one.
 */
data class StatusLine(
    val key: String,
    val mark: LineMark,
    val label: String,
    val spoken: String,
    val action: String,
    val doing: String,
    val order: LineOrder,
    /** The user may do it: the thread's access, or triage for wake and un-settle. */
    val allowed: Boolean = true,
) {
    companion object {
        /** The [key] of the line that the setup of the thread's worktree leaves; it opens the setup's sheet. */
        const val SETUP = "setup"

        /** The [key] of the line of the agents at work; it opens their sheet. */
        const val AGENTS = "agents"

        /** The [key] of the line that says what a captain or its threads do; it opens their page. */
        const val CAPTAIN = "captain"
    }
}

/**
 * One piece of work that outlives the turn (`OrchestrationV2PendingBackgroundTask`). [childThreadId]: a subagent's thread;
 * [needsUser]: only the user can end it, such as with a sign-in; [itemId] or [nativeItemId] name the item that started it.
 */
data class BackgroundWork(
    val id: String,
    val kind: String,
    val description: String?,
    val awaited: Boolean = false,
    val childThreadId: String? = null,
    val needsUser: Boolean = false,
    val command: String? = null,
    val itemId: String? = null,
    val nativeItemId: String? = null,
)

/** `PendingBackgroundWorkItem`: a row of the background-work sheet. [kind] is one of T3's four; [childThreadId] only for a subagent. */
data class BackgroundRow(val id: String, val kind: String, val label: String, val childThreadId: String?, val needsUser: Boolean = false)

/** What the shell says of the thread, as the lines need it. Times in ms; 0 is none. */
class LifecycleFacts(
    /** `effectiveSnoozed`: snoozed, and nothing has woken it early. */
    val snoozed: Boolean = false,
    val snoozedUntil: Long = 0,
    val settled: Boolean = false,
    val lastVisitedAt: Long = 0,
    val runCompletedAt: Long = 0,
    /** The usage-limit card holds this snooze and its Wake now. */
    val limitOwnsSnooze: Boolean = false,
    val background: List<BackgroundWork> = emptyList(),
    val canOperate: Boolean = true,
)

object Lifecycle {
    /** `INDEFINITE_SNOOZE_UNTIL`, 9999-12-31T23:59:59Z. */
    const val INDEFINITE = 253_402_300_799_000L

    /** What waits on the user, the background line, then the lifecycle line, as T3 closes the feed with them. */
    fun lines(f: LifecycleFacts, now: Long): List<StatusLine> {
        val (forUser, others) = f.background.partition { it.needsUser }
        val background = background(f, others)
        return listOfNotNull(userLine(f, forUser, stop = background == null), background, lifecycle(f, now))
    }

    /** "Waiting on you · Unlock the phone". One Stop ends the whole run, so only one line offers it. */
    private fun userLine(f: LifecycleFacts, tasks: List<BackgroundWork>, stop: Boolean): StatusLine? {
        if (tasks.isEmpty()) return null
        val title = "Waiting on you · ${withAnd(rows(tasks).map { it.label })}"
        return StatusLine("user-action", LineMark.User, title, title, if (stop) "Stop" else "", "Stopping...", LineOrder.StopBackground, f.canOperate)
    }

    private fun background(f: LifecycleFacts, tasks: List<BackgroundWork>): StatusLine? {
        val (title, waiting, _) = presentBackground(tasks) ?: return null
        return StatusLine(
            "background", if (waiting) LineMark.People else LineMark.Terminal, title, "$title: ${compactLabels(rows(tasks)).joinToString(", ")}",
            "Stop", "Stopping...", LineOrder.StopBackground, f.canOperate,
        )
    }

    /** T3 ThreadFeed.tsx and threadWorkflows.ts `hasPendingMergeBack`: a side thread's context waits for the next message. */
    fun mergedBack(threadId: String, transfers: List<ContextTransfer>, runs: List<Run>): StatusLine? {
        // A message on its way already takes it along.
        if (runs.any { it.status == RunStatus.Queued }) return null
        if (transfers.none { it.type == "merge_back" && it.status == "pending" && it.targetThreadId == threadId && it.error == null }) return null
        return StatusLine("merge-back", LineMark.Merged, MERGED_BACK, MERGED_BACK, "", "", LineOrder.Dismiss)
    }

    private const val MERGED_BACK = "Context merged back. Your next message will include it."

    private fun lifecycle(f: LifecycleFacts, now: Long): StatusLine? {
        val snoozed = f.snoozed && !f.limitOwnsSnooze
        val woke = wokeUnseen(wokeAt(f, now), f.settled, f.lastVisitedAt, f.runCompletedAt)
        if (!(snoozed || f.settled || woke)) return null
        val wake = if (snoozed && f.snoozedUntil != 0L && f.snoozedUntil < INDEFINITE && f.snoozedUntil > now) wakeLabel(f.snoozedUntil, now) else null
        val label = when {
            snoozed -> if (wake == null) "Snoozed" else "Snoozed, $wake left"
            f.settled -> "Settled"
            else -> "Woke from snooze"
        }
        return when {
            snoozed -> StatusLine("lifecycle", LineMark.Alarm, label, label, "Wake now", "Waking...", LineOrder.Wake)
            f.settled -> StatusLine("lifecycle", LineMark.Settled, label, label, "Un-settle", "Un-settling...", LineOrder.Unsettle)
            else -> StatusLine("lifecycle", LineMark.Alarm, label, label, "Dismiss", "Dismissing...", LineOrder.Dismiss, f.canOperate)
        }
    }

    /**
     * `threadWokeAt`, its timer wake: the snooze ended by its clock. A thread that raised its hand early says so with its
     * own card or bar, so that wake is not told here again.
     */
    fun wokeAt(f: LifecycleFacts, now: Long): Long = if (f.snoozedUntil != 0L && f.snoozedUntil <= now && !f.snoozed) f.snoozedUntil else 0L

    /** `isThreadWokeUnseen`: it woke after the user last saw it; a run that ended after the visit counts as seen. */
    fun wokeUnseen(wokeAt: Long, settled: Boolean, lastVisitedAt: Long, runCompletedAt: Long): Boolean {
        if (wokeAt == 0L || settled) return false
        return listOf(lastVisitedAt, runCompletedAt).filter { it != 0L }.all { it < wokeAt }
    }

    /** `snoozeWakeLabel`: in clock minutes, "45m", "3h", "2d". */
    fun wakeLabel(until: Long, now: Long): String {
        if (until >= INDEFINITE) return "\u221E"
        if (until <= now) return "now"
        val minutes = maxOf(1L, Math.floorDiv(until, 60_000L) - Math.floorDiv(now, 60_000L))
        return when {
            minutes < 60 -> "${minutes}m"
            minutes < 24 * 60 -> "${ceilDiv(minutes, 60)}h"
            else -> "${ceilDiv(minutes, 24 * 60)}d"
        }
    }

    /** `presentPendingBackgroundWork`: its title, whether the agent waits on it, and the label of each piece. */
    fun presentBackground(tasks: List<BackgroundWork>): Triple<String, Boolean, List<String>>? {
        if (tasks.isEmpty()) return null
        val waiting = tasks.any { it.awaited || it.kind == "subagent" || it.kind == "background_task" }
        val items = rows(tasks)
        if (items.size == 1) {
            val only = items[0]
            val noun = KINDS.getValue(only.kind).singular
            val title = if (only.label != noun) (if (waiting) "Waiting · ${only.label}" else "Running · ${only.label}")
            else (if (waiting) "Waiting on a" else "Running a") + " $noun"
            return Triple(title, waiting, listOf(only.label))
        }
        val counts = LinkedHashMap<String, Int>()
        for (row in items) counts[row.kind] = (counts[row.kind] ?: 0) + 1
        val parts = counts.map { (kind, n) -> "$n ${if (n == 1) KINDS.getValue(kind).singular else KINDS.getValue(kind).plural}" }
        val groups = withAnd(parts)
        return Triple(if (waiting) "Waiting on $groups" else "Running $groups", waiting, items.map { it.label })
    }

    /** `compactBackgroundWorkLabels`: several watched pull requests are told of in one go. */
    private fun compactLabels(rows: List<BackgroundRow>): List<String> {
        val watches = rows.filter { it.kind == "monitor" && it.id.startsWith(WatchedPull.TASK) && '#' in it.id }
        if (watches.size < 2) return rows.map { it.label }
        val numbers = watches.map { it.id.substring(it.id.lastIndexOf('#')) }
        val names = if (numbers.toSet().size == numbers.size) numbers else watches.map { it.id.removePrefix(WatchedPull.TASK) }
        return rows.mapNotNull { row ->
            if (row === watches[0]) "Watching pull requests ${withAnd(names)}" else row.label.takeUnless { row in watches }
        }
    }

    private fun withAnd(parts: List<String>): String = if (parts.size <= 1) parts.joinToString("") else parts.dropLast(1).joinToString(", ") + " and " + parts.last()

    /** The pieces as the sheet lists them: those that wait on the user, then subagents, commands, monitors, then the rest, each in its order. */
    fun rows(tasks: List<BackgroundWork>): List<BackgroundRow> = tasks.map { t ->
        val kind = t.kind.takeIf(KINDS::containsKey) ?: "background_task"
        BackgroundRow(t.id, kind, labelOf(t), t.childThreadId.takeIf { kind == "subagent" }, t.needsUser)
    }.sortedWith(compareBy<BackgroundRow> { !it.needsUser }.thenBy { KINDS.getValue(it.kind).order })

    private fun labelOf(t: BackgroundWork): String {
        val kind = t.kind.takeIf(KINDS::containsKey) ?: "background_task"
        val d = t.description?.trim()
        val label = when {
            d == null -> null
            kind == "subagent" -> Agents.titleOf(d, "").trim()
            kind == "command" || kind == "monitor" -> CommandLabel.display(d)
            else -> d
        }
        return if (label.isNullOrEmpty()) KINDS.getValue(kind).singular else label
    }

    private class Kind(val order: Int, val singular: String, val plural: String)

    private val KINDS = mapOf(
        "subagent" to Kind(0, "subagent", "subagents"),
        "command" to Kind(1, "command", "commands"),
        "monitor" to Kind(2, "monitor", "monitors"),
        "background_task" to Kind(3, "background task", "background tasks"),
    )

    private fun ceilDiv(a: Long, b: Long) = -Math.floorDiv(-a, b)
}
