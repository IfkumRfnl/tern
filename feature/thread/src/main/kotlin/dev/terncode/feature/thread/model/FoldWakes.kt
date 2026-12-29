// Ported from T3 Code packages/client-runtime/src/state/subagentRuntime.ts (`createSubagentWakeMatcher`) and
// work-log/threadFeed.ts (`groupFeedEntriesByRun`, `separateSubagentWakeRunIds`) at bd8b92385, MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.NotificationItem
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What a notification is about, as far as it can wake the turn that waited for it. Read once per item. */
internal class WakeSource(val tasks: List<String>, val childThread: String?, val run: String?) {
    companion object {
        fun of(item: NotificationItem): WakeSource? {
            if (item.outcome == "updated" || item.outcome == "unknown") return null
            val o = item.source?.let { raw -> runCatching { raw.parse() as? JsonObject }.getOrNull() } ?: return null
            fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
            return when (text("kind")) {
                "delegated_task" -> (o["taskIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.takeIf { it.isNotEmpty() }?.let { WakeSource(it, null, null) }
                "subagent" -> WakeSource(emptyList(), text("childThreadId"), item.sourceRunId)
                else -> null
            }
        }
    }
}

/**
 * Runs that the end of a subagent woke, by the run whose turn started that subagent: they fold with it. A run that still
 * answers keeps its own lines, and so does the latest one when it did not complete. [entries]: their notifications.
 */
internal class FoldWakes private constructor(private val targets: Map<String, String>, val entries: Set<String>) {
    fun runOf(e: Entry): String? = e.runId?.let { targets[it] ?: it }

    /** The runs folded into [run], in no order. */
    fun of(run: String): List<String> = if (targets.isEmpty()) emptyList() else targets.filterValues { it == run }.keys.toList()

    companion object {
        val NONE = FoldWakes(emptyMap(), emptySet())

        fun of(entries: List<Entry>, runs: Map<String, Run>): FoldWakes {
            if (entries.none { it.kind == EntryKind.Agent }) return NONE
            val latest = runs.values.filter { it.status != RunStatus.Queued }.maxByOrNull { it.ordinal }
            val tasks = HashMap<String, String>()
            val threads = HashMap<String, String>()
            val targets = HashMap<String, String>()
            val woken = HashSet<String>()
            var previous: String? = null
            for (e in entries) {
                val own = e.runId ?: continue
                if (e.kind == EntryKind.User) {
                    previous = own
                    continue
                }
                if (previous != null && previous != own && own !in targets && isOver(runs[own], latest)) {
                    val wake = (e.source?.pieces?.firstOrNull() as? Piece.Note)?.wake
                    val launched = wake != null && if (wake.tasks.isNotEmpty()) wake.tasks.all { tasks[it] == previous } else (wake.run ?: wake.childThread?.let(threads::get)) == previous
                    if (launched) {
                        targets[own] = previous
                        woken += e.key
                    }
                }
                val run = targets[own] ?: own
                if (e.kind == EntryKind.Agent) for (p in e.source?.pieces.orEmpty()) if (p is Piece.Agent) {
                    tasks[p.task] = run
                    p.childThread?.let { threads[it] = run }
                }
                previous = run
            }
            return if (targets.isEmpty()) NONE else FoldWakes(targets, woken)
        }

        private fun isOver(run: Run?, latest: Run?): Boolean = when (run?.status) {
            null, RunStatus.Completed -> true
            RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting -> false
            else -> run !== latest
        }
    }
}

/** The rows of a compaction, as T3 shows them once. */
internal object Compactions {
    private fun itemOf(e: Entry) = (e.source?.pieces?.firstOrNull() as? Piece.Note)?.compaction

    fun isOne(e: Entry): Boolean = itemOf(e) != null

    /** Of those of one run that stand together the last stays, unless an earlier one failed; the `/compact` that asked goes once its compaction is there. */
    fun once(entries: List<Entry>): List<Entry> {
        if (entries.none(::isOne)) return entries
        val done = entries.mapNotNullTo(HashSet()) { e -> e.runId?.takeIf { isOne(e) } }
        val out = ArrayList<Entry>(entries.size)
        for (e in entries) {
            if (e.runId in done && (e.source?.pieces?.firstOrNull() as? Piece.Note)?.asksCompaction == true) continue
            val last = out.lastOrNull()
            if (last != null && isOne(e) && isOne(last) && last.runId == e.runId && itemOf(last)?.status != dev.terncode.protocol.model.ItemStatus.Failed) out[out.lastIndex] = e
            else out += e
        }
        return if (out.size == entries.size) entries else out
    }
}
