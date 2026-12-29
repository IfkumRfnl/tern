// The behaviour of T3 Code's apps/mobile/src/state/use-terminal-session.ts (MIT, see NOTICE), at T3 main 2fe9f932:
// a connection that may read terminals but not operate them observes with `terminal.observe` and types nothing.
package dev.terncode.feature.terminal

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TerminalWatchTest {
    private class Machine(val replies: Map<String, Told>) : MachineCalls {
        override val environmentId = "env-1"
        override val name = "Test machine"
        override val online: StateFlow<Boolean> = MutableStateFlow(true)
        override val config: StateFlow<JsonObject> = MutableStateFlow(JsonObject(emptyMap()))
        val followed = ArrayList<Pair<String, JsonObject>>()
        val asked = ArrayList<String>()

        override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer {
            asked += method
            return Answer.Given(JsonObject(emptyMap()))
        }

        override fun follow(method: String, payload: JsonObject, again: Boolean): Flow<Told> {
            followed += method to payload
            return flowOf(replies[method] ?: Told.Ended)
        }

        override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
        override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
        override suspend fun fetch(resource: JsonObject, into: File): Boolean = false
    }

    private val denied = Told.Refused("The authenticated token is missing required scope: terminal:operate.", "EnvironmentAuthorizationError")

    private val snapshot = Told.Value(buildJsonObject {
        put("type", "snapshot")
        putJsonObject("snapshot") {
            put("status", "running")
            put("history", "hello from the agent")
            put("cols", 40)
            put("rows", 5)
            put("sequence", 1)
        }
    })

    private fun opened(machine: Machine, test: suspend (TerminalSession) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = TerminalSession(machine, TerminalPlace("thread-1", "/work/app", ""), "term-1", scope)
            session.resizeForTest(80, 24)
            withTimeout(5_000) { while (session.phase == Phase.Opening) delay(10) }
            test(session)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a connection that may not operate terminals watches with terminal observe`() {
        val machine = Machine(mapOf("terminal.attach" to denied, "terminal.observe" to snapshot))
        opened(machine) { session ->
            assertEquals(listOf("terminal.attach", "terminal.observe"), machine.followed.map { it.first })
            val payload = machine.followed[1].second
            assertEquals(setOf("threadId", "terminalId", "supportsSnapshotSequenceState", "maxHistoryBytes"), payload.keys, "T3 d5a1b0c0b: a watched terminal also asks for a bounded history")
            assertEquals("term-1", payload["terminalId"]?.jsonPrimitive?.content)
            assertTrue(session.watching)
            assertEquals(Phase.Running, session.phase)
            assertEquals("Viewing terminal output.", session.words)
            assertTrue("hello from the agent" in session.textForTest())
            session.write("ls\r")
            delay(50)
            assertFalse("terminal.write" in machine.asked)
        }
    }

    @Test
    fun `a connection that may not even read terminals is told so`() {
        opened(Machine(mapOf("terminal.attach" to denied, "terminal.observe" to denied))) { session ->
            assertEquals(Phase.Failed, session.phase)
            assertEquals("This connection does not have permission to view terminals.", session.words)
        }
    }

    @Test
    fun `any other refusal stays the machine's own words`() {
        val machine = Machine(mapOf("terminal.attach" to Told.Refused("No such folder", "TerminalCwdError")))
        opened(machine) { session ->
            assertFalse(session.watching)
            assertEquals(Phase.Failed, session.phase)
            assertEquals("No such folder", session.words)
            assertEquals(listOf("terminal.attach"), machine.followed.map { it.first })
        }
    }
}
