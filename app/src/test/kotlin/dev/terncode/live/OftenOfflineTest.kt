package dev.terncode.live

import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** T3 `leftOutEnvironmentIds` (workspace.ts at 56ac8dcc4, #49772). */
class OftenOfflineTest {
    private fun seen(state: SessionState, alwaysOn: Boolean?, problem: SessionProblem? = null) = OftenOffline.Seen(SessionStatus(state, problem = problem), alwaysOn)

    @Test
    fun `a laptop that does not answer is not waited for while another machine is there`() {
        val laptop = seen(SessionState.Backoff, alwaysOn = false, SessionProblem.Unreachable)
        assertEquals(setOf("laptop"), OftenOffline.leftOut(mapOf("laptop" to laptop, "desk" to seen(SessionState.Ready, true))))
        assertEquals(setOf("laptop"), OftenOffline.leftOut(mapOf("laptop" to laptop, "desk" to seen(SessionState.Opening, null))))
        // Alone, or next to failed machines only, it is still the user's workspace.
        assertEquals(emptySet<String>(), OftenOffline.leftOut(mapOf("laptop" to laptop)))
        assertEquals(emptySet<String>(), OftenOffline.leftOut(mapOf("laptop" to laptop, "desk" to seen(SessionState.Blocked, true))))
        // A machine that waits for approval, or does not say, is waited for.
        assertEquals(emptySet<String>(), OftenOffline.leftOut(mapOf("laptop" to seen(SessionState.Backoff, false, SessionProblem.ApprovalPending), "desk" to seen(SessionState.Ready, true))))
        assertEquals(emptySet<String>(), OftenOffline.leftOut(mapOf("laptop" to seen(SessionState.Backoff, null), "desk" to seen(SessionState.Ready, true))))
    }

    @Test
    fun `the descriptor says it in the configuration`() {
        assertEquals(false, OftenOffline.alwaysOn(Json.parseToJsonElement("""{"environment":{"environmentId":"e","alwaysOn":false}}""").jsonObject))
        assertEquals(null, OftenOffline.alwaysOn(Json.parseToJsonElement("""{"environment":{"environmentId":"e"}}""").jsonObject))
    }
}
