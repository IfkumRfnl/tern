// Ported from T3 Code packages/client-runtime/src/state/threadExecution.ts (formatProviderSubagentStatus, SUBAGENT_STATUS_LABELS)
// and packages/shared/src/orchestrationTimingCopy.ts (formatDuration) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * A thread that is a provider's own subagent (Claude's Task, Codex's native agents): it runs on its own and takes no messages,
 * so a read-only bar stands where the composer would. [status] is its root turn's, null before it has one; times in ms or null.
 */
@Immutable
data class SubagentBar(val status: String?, val startedAt: Long?, val completedAt: Long?, val parentId: String?) {
    val live: Boolean get() = status in LIVE
}

private val LIVE = setOf("pending", "running", "waiting")

private val LABELS = mapOf(
    "idle" to "Idle", "pending" to "Working", "running" to "Working", "waiting" to "Waiting", "completed" to "Completed",
    "interrupted" to "Interrupted", "failed" to "Failed", "cancelled" to "Cancelled", "rolled_back" to "Cancelled",
)

/** "Working 1m 5s", "Completed in 12s", "Failed"; "Starting" before the root turn is there. */
fun subagentStatusWords(bar: SubagentBar, nowMs: Long): String {
    val status = bar.status ?: return "Starting"
    val label = LABELS[status] ?: status.replaceFirstChar { it.uppercaseChar() }
    if (!bar.live && status != "completed") return label
    val start = bar.startedAt ?: return label
    val end = if (bar.live) nowMs else bar.completedAt ?: return label
    val elapsed = durationWords(maxOf(1_000L, (end - start) / 1_000 * 1_000))
    return if (bar.live) "$label $elapsed" else "$label in $elapsed"
}

/** T3's `formatDuration`: "850ms", "4.2s", "42s", "3m 5s", "1h 2m 3s", "2h 5s", "2h". */
fun durationWords(ms: Long): String {
    if (ms < 0) return "0ms"
    if (ms < 1_000) return "${maxOf(1L, ms)}ms"
    if (ms < 10_000) return "${(ms / 100.0).roundToLong() / 10.0}s".replace(".0s", "s")
    val total = (ms / 1_000.0).roundToLong()
    if (total < 60) return "${total}s"
    val hours = floor(total / 3_600.0).toLong()
    val minutes = (total % 3_600) / 60
    val seconds = total % 60
    if (hours == 0L) return "${minutes}m ${seconds}s"
    if (minutes > 0) return "${hours}h ${minutes}m ${seconds}s"
    return if (seconds > 0) "${hours}h ${seconds}s" else "${hours}h"
}
