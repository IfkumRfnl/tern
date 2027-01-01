// Ported from T3 Code packages/shared/src/orchestrationV2Timeline.ts at 7a93e6fa (MIT, see NOTICE).
package dev.terncode.sync.thread

import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.InterruptResultItem
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunAttempt
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem

/** Which items of the thread itself belong in its timeline. Inherited and synthetic rows are not asked. */
internal object TurnItemVisibility {
    /** All that a run says about its items: whether they show. Runs of the same class hide the same items. */
    enum class RunClass { Open, Held, RolledBack }

    fun classOf(run: Run?): RunClass = when {
        run == null -> RunClass.Open
        run.status == RunStatus.RolledBack -> RunClass.RolledBack
        // A run that started received its queued input, even if recovery cancelled it later.
        run.status == RunStatus.Queued || (run.status == RunStatus.Cancelled && run.startedAt == null) -> RunClass.Held
        else -> RunClass.Open
    }

    fun isSuperseded(attempt: RunAttempt): Boolean = attempt.status == "superseded"

    private fun isQueuedInput(item: TurnItem) = item is UserMessageItem && item.inputIntent == "queued_turn"

    /** One item. [run] is the item's run, if it is known. */
    fun isVisible(item: TurnItem, run: Run?, attempts: List<RunAttempt>, items: List<TurnItem>): Boolean {
        if (item.runId != null) when (classOf(run)) {
            RunClass.RolledBack -> return false
            // A steer can return to the queue before delivery: hidden until its run starts.
            RunClass.Held -> if (isQueuedInput(item)) return false
            RunClass.Open -> Unit
        }
        return !isSupersededInterrupt(item, attempts, items)
    }

    /** Paired stop-then-steer results show; legacy plain-steer results without a request of their run do not. */
    private fun isSupersededInterrupt(item: TurnItem, attempts: List<RunAttempt>, items: List<TurnItem>): Boolean {
        if (item !is InterruptResultItem || item.runId == null || item.nodeId == null) return false
        if (attempts.none { it.runId == item.runId && it.rootNodeId == item.nodeId && isSuperseded(it) }) return false
        return items.none { it is InterruptRequestItem && it.runId == item.runId }
    }

    /** A test for many items, or null when nothing at all is hidden. */
    fun forAll(data: ThreadData): ((TurnItem) -> Boolean)? {
        val classes = HashMap<String, RunClass>()
        for (run in data.records.runs) classOf(run).let { if (it != RunClass.Open) classes[run.id] = it else classes.remove(run.id) }
        val superseded = HashMap<String, MutableSet<String?>>()
        for (attempt in data.records.attempts) if (isSuperseded(attempt)) superseded.getOrPut(attempt.runId) { HashSet() } += attempt.rootNodeId
        if (classes.isEmpty() && superseded.isEmpty()) return null
        val asked = HashSet<String?>()
        if (superseded.isNotEmpty()) for (item in data.items) if (item is InterruptRequestItem) asked += item.runId
        return visible@{ item ->
            val runId = item.runId ?: return@visible true
            val kind = classes[runId]
            if (kind == RunClass.RolledBack || (kind == RunClass.Held && isQueuedInput(item))) return@visible false
            !(item is InterruptResultItem && item.nodeId != null && superseded[runId]?.contains(item.nodeId) == true && runId !in asked)
        }
    }
}
