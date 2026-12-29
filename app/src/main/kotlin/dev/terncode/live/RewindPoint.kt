// Ported from T3 Code packages/client-runtime/src/state/threadCheckpoints.ts (findRevertCheckpoint) and
// operations/commands.ts (revertThreadCheckpoint) at 4fd81eb94 (#49762) (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.protocol.model.Checkpoint
import dev.terncode.protocol.model.CheckpointScope

/** Where a rewind to the end of a run goes, and what it can take back. Pure. */
internal object RewindPoint {
    /**
     * T3 `findRevertCheckpoint`: the last checkpoint of the thread's own timeline (never a tracked repository's) that is not
     * stale, of run [turnCount]; before the first run (0), or for a thread whose runs were handed over, the baseline or the
     * conversation-only point at that ordinal.
     */
    fun find(checkpoints: List<Checkpoint>, scopes: List<CheckpointScope>, turnCount: Long): Checkpoint? {
        val repositories = scopes.filter { it.repositoryPath != null }.mapTo(HashSet()) { it.id }
        return checkpoints.lastOrNull { c ->
            c.scopeId !in repositories && c.status != STALE && (
                c.appRunOrdinal?.toLong() == turnCount ||
                    c.appRunOrdinal == null && c.ordinalWithinScope.toLong() == turnCount && (turnCount == 0L || c.conversationOnly)
                )
        }
    }

    /** What T3 refuses: files from a point that kept only the conversation or has no copy of them; any stale point. */
    fun refusal(point: Checkpoint?, files: Boolean): String? = when {
        point == null || point.status == STALE -> "T3 kept no way back to here"
        files && (point.conversationOnly || point.status != READY) -> "T3 has no copy of the files from then. Nothing was rolled back; Thread only is possible"
        else -> null
    }

    private const val STALE = "stale"
    private const val READY = "ready"
}
