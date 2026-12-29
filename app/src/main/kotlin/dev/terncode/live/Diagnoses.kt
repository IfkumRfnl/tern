// Headlines and remedies follow T3 Code packages/client-runtime/src/connection/diagnosis.ts (headline, steps) at 2fe9f932
// (MIT, see NOTICE), for the causes this phone can tell apart.
package dev.terncode.live

import dev.terncode.feature.settings.DiagnosisCheck
import dev.terncode.feature.settings.MachineDiagnosis
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus

/** Why a machine is not connected, from what the phone saw. Null while it is connected, or switched off. */
internal object Diagnoses {
    fun of(host: String, status: SessionStatus, viaConnect: Boolean, ways: List<String>, serverVersion: String?, appVersion: String, trace: String? = null, retries: Int = 0): MachineDiagnosis? {
        if (status.state == SessionState.Ready || status.state == SessionState.Paused) return null
        val p = status.problem
        val reached = when (p) {
            null -> null
            SessionProblem.Unreachable, SessionProblem.Lost -> false
            SessionProblem.NoRoute -> null
            else -> true
        }
        val checks = listOf(
            DiagnosisCheck("A way this build may use", p != SessionProblem.NoRoute),
            DiagnosisCheck(if (viaConnect) "$host through T3 Connect" else "$host answers", reached),
            DiagnosisCheck("It is the machine that was paired", if (p == SessionProblem.OtherMachine) false else reached?.takeIf { it }),
            DiagnosisCheck("This phone is accepted", when (p) { SessionProblem.NotPaired, SessionProblem.ApprovalPending -> false; SessionProblem.ClientTooOld, SessionProblem.ServerTooOld -> true; else -> null }),
            DiagnosisCheck("Versions fit", when (p) { SessionProblem.ClientTooOld, SessionProblem.ServerTooOld -> false; SessionProblem.OtherMachine, SessionProblem.NotPaired, SessionProblem.ApprovalPending -> null; else -> null }),
        )
        val facts = listOfNotNull(
            "State" to status.state.name,
            p?.let { "Cause" to it.name },
            "Ways" to ways.joinToString(", ").ifEmpty { "none" },
            serverVersion?.let { "T3 Code" to it },
            "Tern Code" to appVersion,
            trace?.let { "Trace ID" to it },
        )
        return MachineDiagnosis(headline(host, p, viaConnect), checks, steps(host, p, viaConnect), facts, retries.takeIf { it > 0 && (status.state == SessionState.Backoff || status.state == SessionState.Resolving) })
    }

    private fun headline(host: String, p: SessionProblem?, viaConnect: Boolean): String = when (p) {
        null -> "Connecting to $host"
        SessionProblem.NotPaired -> if (viaConnect) "T3 Connect did not accept this device's sign-in" else "T3 Code on $host did not accept this device"
        SessionProblem.ClientTooOld -> "$host needs a newer Tern Code"
        SessionProblem.ServerTooOld -> "$host runs an older T3 Code"
        SessionProblem.NoRoute -> "No way to $host that this build may use"
        SessionProblem.ApprovalPending -> "$host is waiting for someone to approve this device"
        SessionProblem.OtherMachine -> "Another machine answers at $host's address"
        SessionProblem.Unreachable -> if (viaConnect) "T3 Connect could not reach $host's tunnel" else "T3 Code on $host did not answer"
        SessionProblem.Lost -> "The connection to $host was lost"
    }

    private fun steps(host: String, p: SessionProblem?, viaConnect: Boolean): List<String> {
        val checkHost = "On $host, check Settings > Sharing & access or run `t3 connect status`."
        return when (p) {
            null -> listOf("Wait a moment. Tern Code retries on its own.")
            SessionProblem.NotPaired -> if (viaConnect) listOf("Sign in to T3 again on this phone.") else listOf("On $host, make a new pairing link in Settings > Sharing & access.", "Pair this phone again with it.")
            SessionProblem.ClientTooOld -> listOf("Update Tern Code.")
            SessionProblem.ServerTooOld -> listOf("Update T3 Code on $host.")
            SessionProblem.NoRoute -> listOf("Pair again with a link to an address this build may use.")
            SessionProblem.ApprovalPending -> listOf("On a device already connected to $host, open Settings > Sharing & access and approve this device.")
            SessionProblem.OtherMachine -> listOf("Another machine may have taken $host's address. Check that $host is the one there.", "If $host moved, pair this phone again.")
            SessionProblem.Unreachable -> if (viaConnect) listOf(checkHost) else listOf("Check that $host is awake and T3 Code runs on it.", "Check that this phone is on a network that reaches it: the same Wi-Fi, or your tailnet.")
            SessionProblem.Lost -> listOf("Tern Code reconnects on its own. Tap Reconnect to try now.")
        }
    }
}
