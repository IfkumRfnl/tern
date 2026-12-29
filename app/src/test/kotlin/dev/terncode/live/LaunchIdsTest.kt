// The case of T3 Code packages/client-runtime/src/errors/orchestration.test.ts at 0712a043 (#49292) (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LaunchIdsTest {
    /** As the wire brings an `OrchestrationV2ThreadLaunchError`. */
    private fun launchError(more: String = ""): Answer {
        val error = Json.parseToJsonElement("""{"_tag":"OrchestrationV2ThreadLaunchError","commandId":"command-1","projectId":"project-1","message":"Failed to launch thread"$more}""").jsonObject
        return Answer.Refused(error["message"]!!.toString(), "OrchestrationV2ThreadLaunchError", error)
    }

    @Test
    fun `recognizes a launch refused because its thread id is taken, after a wire round trip`() {
        assertTrue(LaunchIds.taken(launchError(""","threadIdTaken":true""")))
        assertFalse(LaunchIds.taken(launchError()))
        assertFalse(LaunchIds.taken(Answer.Refused("Failed to launch thread")))
        assertFalse(LaunchIds.taken(Answer.Refused("x", "OrchestrationDispatchCommandError", JsonObject(mapOf("threadIdTaken" to JsonPrimitive(true))))))
        assertFalse(LaunchIds.taken(Answer.None))
    }

    @Test
    fun `the launch goes again as a new command under a new thread id, the rest as it was`() {
        val payload = Json.parseToJsonElement("""{"commandId":"command-1","threadId":"thread-1","projectId":"p","initialMessage":{"messageId":"m","text":"hi"}}""").jsonObject
        val id = LaunchIds.newThreadId()
        val again = LaunchIds.renewed(payload, id)
        assertEquals(JsonPrimitive(id), again["threadId"])
        assertNotEquals(payload["commandId"], again["commandId"])
        assertEquals(payload - "threadId" - "commandId", again - "threadId" - "commandId")
        assertTrue(id.startsWith("thread-") && id != LaunchIds.newThreadId())
    }
}
