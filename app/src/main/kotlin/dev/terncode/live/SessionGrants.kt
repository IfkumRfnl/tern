// What a session may do follows T3 Code packages/client-runtime/src/state/commandPermissions.ts (permissionAtom, authorize)
// and packages/client-runtime/src/rpc/client.ts (scopeRequiredError) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.Grants
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.value
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement

/**
 * The scopes of this phone's session on one machine (D14), read from `/api/auth/session` each time the machine comes back. Kept
 * for the process only; the token itself never passes here. A limited pairing then shows only what it may do, and nothing it may
 * not do is sent.
 */
internal class SessionGrants(private val calls: MachineCalls, private val scope: CoroutineScope = SCOPE) {
    private val flow = MutableStateFlow(Grants.UNKNOWN)
    val grants: StateFlow<Grants> get() = flow

    private val reading = AtomicBoolean()

    @Volatile
    private var wasOnline = false

    /** The machine's state now. Coming online, the session is read again: the pairing may be another one. */
    fun online(on: Boolean) {
        val came = on && !wasOnline
        wasOnline = on
        if (came) read()
    }

    private fun read() {
        if (!reading.compareAndSet(false, true)) return
        scope.launch {
            try {
                val session = Grants.of(calls.http(SESSION, null, READ_MILLIS).value)
                // A session that could not be read keeps what was known: the server still decides.
                if (session.known) flow.value = session
            } finally {
                reading.set(false)
            }
        }
    }

    /**
     * T3 `authorize`: null when [method] may go. A command that needs a scope waits a moment for the session to be read, then is
     * refused here, in T3's words, without being sent.
     */
    suspend fun refusal(method: String, payload: JsonElement?): Answer? {
        if (Grants.required(method, payload).isEmpty()) return null
        val now = flow.value.takeIf { it.known } ?: withTimeoutOrNull(WAIT_MILLIS) { flow.first { it.known } } ?: flow.value
        val missing = now.missing(method, payload) ?: return null
        return Answer.Refused("This connection requires $missing.", "EnvironmentAuthorizationError")
    }

    private companion object {
        const val SESSION = "api/auth/session"
        const val READ_MILLIS = 15_000L
        const val WAIT_MILLIS = 6_000L
        val SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
