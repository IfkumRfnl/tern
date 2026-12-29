// What the lines send follows T3 Code apps/mobile/src/features/threads/ThreadDetailScreen.tsx (runStatusAction) and
// packages/client-runtime/src/operations/commands.ts (interruptThreadTurn: `thread.stop`, else `run.interrupt` on older
// servers) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.items
import dev.terncode.calls.text
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.bucketOf
import dev.terncode.feature.inbox.sync.ShellRows
import dev.terncode.feature.thread.model.BackgroundWork
import dev.terncode.feature.thread.model.Lifecycle
import dev.terncode.feature.thread.model.LifecycleFacts
import dev.terncode.feature.thread.model.LineOrder
import dev.terncode.feature.thread.model.StatusLine
import dev.terncode.protocol.model.ShellThread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.put
import java.time.Instant

/** What the shell says of the thread for its lines, without the clock: equal while nothing of it changes. Times in ms. */
internal data class LineInputs(
    val snoozedUntil: Long = 0,
    /** It asked for something, or failed, while snoozed: the snooze is over early. */
    val raised: Boolean = false,
    val settled: Boolean = false,
    val lastVisitedAt: Long = 0,
    val runCompletedAt: Long = 0,
    val limitOwnsSnooze: Boolean = false,
    val background: List<BackgroundWork> = emptyList(),
    val latestRunId: String? = null,
)

/** The lines at the end of a thread: its background work, its snooze or settling; and what their actions send. */
internal class LiveLines(private val backend: Backend, private val key: ThreadKey, private val scope: CoroutineScope, private val changed: () -> Unit) {
    private var ticking: Job? = null

    fun read(t: ShellThread): LineInputs {
        val until = ShellRows.millis(t.snoozedUntil)
        return LineInputs(
            snoozedUntil = until,
            // The inbox's own rule, with a clock before any snooze ends: not Snoozed then means it raised its hand.
            raised = until > 0 && bucketOf(ShellRows.facts(t), 0) != Bucket.Snoozed,
            settled = t.settledOverride == "settled",
            lastVisitedAt = ShellRows.millis(t.lastVisitedAt),
            runCompletedAt = ShellRows.millis(t.latestRunCompletedAt),
            // The usage-limit card shows this snooze and its Wake now.
            limitOwnsSnooze = LimitNotice.of(t, System.currentTimeMillis())?.snoozed == true,
            background = background(t),
            latestRunId = t.latestRunId,
        )
    }

    /** The lines now; while a snooze counts down, they are made again each minute. */
    fun lines(inputs: LineInputs): List<StatusLine> {
        val now = System.currentTimeMillis()
        val snoozed = inputs.snoozedUntil > now && !inputs.raised
        tick(snoozed)
        val facts = LifecycleFacts(snoozed, inputs.snoozedUntil, inputs.settled, inputs.lastVisitedAt, inputs.runCompletedAt, inputs.limitOwnsSnooze, inputs.background)
        return Lifecycle.lines(facts, now)
    }

    /** [run]: the run that holds the background work, as the thread's records say; for a machine without `thread.stop`. */
    fun act(order: LineOrder, inputs: LineInputs, run: String?) {
        when (order) {
            LineOrder.Wake, LineOrder.Unsettle -> backend.inbox.dispatch(InboxAction.MoveToRecent(key))
            LineOrder.Dismiss -> {
                val at = Lifecycle.wokeAt(LifecycleFacts(snoozedUntil = inputs.snoozedUntil), System.currentTimeMillis()).takeIf { it != 0L } ?: System.currentTimeMillis()
                backend.on(key.environmentId, { backend.notice("The machine is not there") }) { m ->
                    runCatching { m.submit(Payloads.visit(key.threadId, Instant.ofEpochMilli(at).toString(), opened = false)) }
                }
            }
            LineOrder.StopBackground -> scope.launch {
                val calls = backend.calls(key.environmentId)
                val stop = BackgroundStop.of(calls.config.value.at("environment", "capabilities").flag("threadStop"), run ?: inputs.latestRunId)
                    ?: return@launch backend.notice("Could not update thread: no run to stop")
                calls.order(stop.type, key.threadId) {
                    stop.runId?.let {
                        put("runId", it)
                        put("holdQueue", true)
                    }
                }?.let { backend.notice("Could not update thread: $it") }
            }
        }
    }

    private fun tick(snoozed: Boolean) {
        if (!snoozed) {
            ticking?.cancel()
            ticking = null
        } else if (ticking?.isActive != true) {
            ticking = scope.launch {
                delay(60_000)
                ticking = null
                changed()
            }
        }
    }

    private fun background(t: ShellThread): List<BackgroundWork> {
        val all = t.pendingBackgroundTasks?.let { runCatching { it.parse() }.getOrNull() } ?: return emptyList()
        return all.items.mapNotNull { task ->
            val id = task.text("taskId") ?: return@mapNotNull null
            BackgroundWork(
                id, task.text("kind").orEmpty(), task.text("description"), task.flag("awaited"), task.text("childThreadId"),
                task.flag("needsUserAction"), task.text("command"), task.text("itemId"), task.text("nativeItemId"),
            )
        }
    }

    fun close() {
        ticking?.cancel()
    }
}
