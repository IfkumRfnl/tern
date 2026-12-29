// Ported from T3 Code packages/client-runtime/src/state/presentation.ts (isExpectedOffline) and state/workspace.ts
// (leftOutEnvironmentIds) at 56ac8dcc4 (#49772) (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Machines that are often offline (`alwaysOn: false`), such as a laptop: not answering is their normal state. Pure. */
internal object OftenOffline {
    /** [status] of a machine whose descriptor says [alwaysOn]; null when it does not say. */
    class Seen(val status: SessionStatus, val alwaysOn: Boolean?)

    /** The descriptor's `alwaysOn` in a configuration as the machine last sent it; null when it does not say. */
    fun alwaysOn(config: JsonObject): Boolean? = ((config["environment"] as? JsonObject)?.get("alwaysOn") as? JsonPrimitive)?.booleanOrNull

    /** T3 `isExpectedOffline`: often offline, and connecting or retrying, unless it waits for approval. */
    fun expected(m: Seen): Boolean = m.alwaysOn == false && (m.status.state in CONNECTING || m.status.state == SessionState.Backoff) &&
        m.status.problem != SessionProblem.ApprovalPending

    /**
     * T3 `leftOutEnvironmentIds`: the machines the inbox does not wait for or report, those expected offline while another
     * machine is connected or connecting. Next to failed machines alone, such a machine is still the user's.
     */
    fun leftOut(machines: Map<String, Seen>): Set<String> {
        val alternative = machines.values.any { !expected(it) && (it.status.state == SessionState.Ready || it.status.state in CONNECTING || it.status.state == SessionState.Backoff) }
        return if (alternative) machines.filterValues(::expected).keys else emptySet()
    }

    private val CONNECTING = setOf(SessionState.Resolving, SessionState.Authorizing, SessionState.Opening, SessionState.ConfigSync)
}
