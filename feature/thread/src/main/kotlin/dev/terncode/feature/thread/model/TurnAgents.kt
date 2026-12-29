// Ported from T3 Code packages/client-runtime/src/state/threadSubagents.ts (deriveThreadTurnSubagents,
// resolveSubagentPillSegment, resolveSubagentStopTarget) and apps/mobile/src/features/threads/threadAgentsPresentation.ts
// (orderAgentsSheetRows), at 2fe9f932, with deduplicateSubagentsByThread at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.Subagent

/** The agents of one turn, oldest first. [latestTurn]: no later turn has run since theirs. */
class TurnRoster(
    val runId: String?,
    val turnActive: Boolean,
    val latestTurn: Boolean,
    val subagents: List<Subagent>,
    val liveCount: Int,
    val settledCount: Int,
)

/** "2/3" while some work ([live]), "3 done" after; [spoken] says it in words. */
data class AgentsPill(val label: String, val spoken: String, val live: Boolean = true)

object TurnAgents {
    private val ACTIVE_RUN = setOf(RunStatus.Preparing, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)
    private val ACTIVE = setOf(ItemStatus.Pending, ItemStatus.Running, ItemStatus.Waiting)
    private val TERMINAL = setOf(ItemStatus.Completed, ItemStatus.Failed, ItemStatus.Cancelled, ItemStatus.Interrupted)

    fun isActive(status: ItemStatus) = status in ACTIVE

    /** `deriveThreadTurnSubagents`: the active run's agents, or the latest turn's, with every live one and every workflow. */
    fun roster(runs: List<Run>, subagents: List<Subagent>): TurnRoster? {
        val rolledBack = runs.filter { it.status == RunStatus.RolledBack }.mapTo(HashSet()) { it.id }
        val eligible = subagents.filter { it.runId == null || it.runId !in rolledBack }
        if (eligible.isEmpty()) return null
        val activeRun = runs.lastOrNull { it.status in ACTIVE_RUN }
        val latestUpdated = eligible.reduce { latest, s -> if (millis(s.updatedAt).orZero() > millis(latest.updatedAt).orZero()) s else latest }
        // Ordinal, not place in the list: a reordered queue can leave the runs out of order. A run not yet started replaced nothing.
        val latestStarted = runs.filter { it.startedAt != null && it.id !in rolledBack }.maxByOrNull { it.ordinal }
        val latestStartedHasAgents = latestStarted != null && eligible.any { it.runId == latestStarted.id }
        val runId = activeRun?.id ?: if (latestStartedHasAgents) latestStarted?.id else latestUpdated.runId
        val chosen = oneByThread(eligible.filter { it.runId == runId || isActive(it.status) || it.workflow != null })
            .sortedWith(compareBy<Subagent> { orderKey(it) }.thenBy { it.id })
        if (chosen.isEmpty()) return null
        return TurnRoster(
            runId = runId,
            turnActive = activeRun != null,
            latestTurn = runId == null || latestStarted == null || runId == latestStarted.id,
            subagents = chosen,
            liveCount = chosen.count { isActive(it.status) },
            settledCount = chosen.count { it.status in TERMINAL },
        )
    }

    /** `deduplicateSubagentsByThread`: follow-ups sent to one thread are one agent, as its latest task stands. */
    private fun oneByThread(all: List<Subagent>): List<Subagent> {
        val latest = LinkedHashMap<String, Subagent>()
        for (s in all) {
            val key = s.childThreadId ?: s.remoteChild?.let { "${it.environmentId}:${it.threadId}" } ?: "task ${s.id}"
            val had = latest[key]
            if (had == null || compareBy(::rank, ::orderKey).compare(s, had) >= 0) latest[key] = s
        }
        return latest.values.toList()
    }

    /** A follow-up that still waits is stamped like one that runs; only its status says so. */
    private fun rank(s: Subagent): Int = if (isActive(s.status) && s.status != ItemStatus.Pending) 1 else 0

    /** `resolveSubagentPillSegment`: finished agents stay reachable until a later turn replaces them. */
    fun pill(turn: TurnRoster?): AgentsPill? {
        if (turn == null) return null
        if (!turn.turnActive && !turn.latestTurn && turn.liveCount == 0 && turn.subagents.none { it.workflow != null }) return null
        val total = turn.subagents.size
        if (turn.liveCount > 0) {
            return AgentsPill("${turn.liveCount}/$total", "${if (turn.liveCount == total) "$total" else "${turn.liveCount} of $total"} ${if (total == 1) "agent" else "agents"} working")
        }
        val done = turn.settledCount
        return AgentsPill("$done done", "$done ${if (done == 1) "agent" else "agents"} done", live = false)
    }

    /**
     * The agents at work as a line that closes the feed, where T3 floats its pill: it scrolls with the thread and covers
     * nothing. Finished agents have none; the line of their run and the thread's menu open them.
     */
    fun line(pill: AgentsPill?): StatusLine? =
        pill?.takeIf { it.live }?.let { StatusLine(StatusLine.AGENTS, LineMark.People, it.spoken, "Open agents, ${it.spoken}", "", "", LineOrder.Dismiss) }

    /** The rows of the agents sheet: the roster's cards, at work first. */
    fun cards(turn: TurnRoster?): List<AgentCard> = turn?.subagents.orEmpty().let { all -> activeFirst(all) { isActive(it.status) }.map(Agents::cardOf) }

    /** A run of the thread is under way: T3's `activeThreadBusy`. */
    fun busy(runs: List<Run>): Boolean = runs.any { it.status in ACTIVE_RUN }

    /** `orderAgentsSheetRows`: the ones at work first, each part in its order. */
    fun <T> activeFirst(rows: List<T>, active: (T) -> Boolean): List<T> = rows.sortedBy { if (active(it)) 0 else 1 }

    /** `resolveSubagentStopTarget` is not null: the row offers Stop. */
    fun canStop(s: Subagent): Boolean {
        if (!isActive(s.status)) return false
        val claude = s.origin == "provider_native" && s.driver == "claudeAgent"
        if (s.workflow != null) return s.status == ItemStatus.Running && claude && !s.nativeTaskRef?.nativeId.isNullOrEmpty()
        if (s.origin == "app_owned" && s.childThreadId != null) return true
        val ref = s.nativeTaskRef
        return claude && s.runId != null && ref?.strength == "strong" && ref.nativeId != null
    }

    private fun orderKey(s: Subagent): Long = millis(s.startedAt ?: s.updatedAt).orZero()

    private fun Long?.orZero() = this ?: 0L
}
