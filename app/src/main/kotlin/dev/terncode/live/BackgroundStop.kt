// Ported from T3 Code packages/client-runtime/src/operations/commands.ts (interruptThreadTurn, without a subagent: the
// `threadStop` capability, else the run that holds the work) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus

/** What a Stop of the background work sends: `thread.stop`, or on an older machine `run.interrupt` of [runId]. */
internal data class BackgroundStop(val type: String, val runId: String?) {
    companion object {
        private val ACTIVE = setOf(RunStatus.Preparing, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)

        /** Null when the machine knows no `thread.stop` and there is no run to interrupt. */
        fun of(threadStop: Boolean, runId: String?): BackgroundStop? = when {
            threadStop -> BackgroundStop("thread.stop", null)
            runId != null -> BackgroundStop("run.interrupt", runId)
            else -> null
        }

        /** The run a Stop names: the last one at work, else the latest, which the background work outlived. */
        fun runOf(runs: List<Run>): String? = (runs.lastOrNull { it.status in ACTIVE } ?: runs.lastOrNull())?.id?.takeIf { it.isNotEmpty() }
    }
}
