// Ported from T3 Code packages/shared/src/orchestrationV2ManualContinuation.ts (unsentManualContinuationSource) and
// packages/client-runtime/src/state/threadExecution.ts (deriveResumableRunId, runProviderSession) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.at
import dev.terncode.calls.maybe
import dev.terncode.protocol.model.ProviderSession
import dev.terncode.protocol.model.Run
import dev.terncode.sync.thread.ThreadData

/** Whether a stopped run can be continued, where its provider cannot resume natively. */
internal object Continuation {
    /** The text a server gives an agent for a continuation with no words of its own. */
    const val FALLBACK_TEXT = "Continue where you left off."

    /**
     * Without native resume the server can only resend a message the provider never received: then the run is resumable,
     * else it is not. With native resume, or where nothing is known of the session, it is.
     */
    fun canContinue(data: ThreadData, run: Run): Boolean {
        val turns = sessionOf(data, run)?.capabilities?.let { runCatching { it.parse() }.getOrNull() }.at("turns")
        return turns.maybe("supportsNativeResume") != false || unsentSource(data, run.id) != null
    }

    private fun sessionOf(data: ThreadData, run: Run): ProviderSession? {
        val records = data.records
        val sessionId = records.providerThreads.firstOrNull { it.id == run.providerThreadId }?.providerSessionId
        return if (sessionId == null) records.providerSessions.lastOrNull { it.providerInstanceId == run.providerInstanceId }
        else records.providerSessions.firstOrNull { it.id == sessionId }
    }

    /**
     * The run whose message a continuation of [continuationOf] would resend because the provider never took it, or null.
     * An accepted attempt delivered everything before it; only a later steering restart's message is unsent.
     */
    fun unsentSource(data: ThreadData, continuationOf: String?): Run? {
        val records = data.records
        val runs = records.runs.associateBy { it.id }
        val accepted = records.providerTurns.filter { !it.promptDropped }.mapNotNullTo(HashSet()) { it.runAttemptId }
        fun latest(runId: String, matches: (dev.terncode.protocol.model.RunAttempt) -> Boolean) =
            records.attempts.filter { it.runId == runId && matches(it) }.maxOfOrNull { it.attemptOrdinal }?.coerceAtLeast(0) ?: 0
        var sourceId = continuationOf
        val visited = HashSet<String>()
        while (sourceId != null && visited.add(sourceId)) {
            val source = runs[sourceId] ?: return null
            val acceptedAt = latest(sourceId) { it.id in accepted }
            val restarted = latest(sourceId) { it.reason == "steering_restart" }
            if (restarted > acceptedAt) return source
            if (acceptedAt > 0) return null
            sourceId = source.manualContinuationOfRunId ?: return source
        }
        return null
    }
}
