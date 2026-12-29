// The behaviour of T3 Code's project script launch (ThreadRouteScreen.tsx handleRunProjectScript, projectScripts.ts) and
// terminal exit (client-runtime state/terminal.ts transitionTerminalLifecycle), MIT, see NOTICE, at T3 main 678a906e.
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
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TerminalLaunchTest {
    private class Machine(val events: List<Told>) : MachineCalls {
        override val environmentId = "env-1"
        override val name = "Test machine"
        override val online: StateFlow<Boolean> = MutableStateFlow(true)
        override val config: StateFlow<JsonObject> = MutableStateFlow(JsonObject(emptyMap()))
        val followed = ArrayList<Pair<String, JsonObject>>()
        val asked = java.util.Collections.synchronizedList(ArrayList<Pair<String, JsonObject>>())

        override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer {
            asked += method to payload
            return Answer.Given(JsonObject(emptyMap()))
        }

        override fun follow(method: String, payload: JsonObject, again: Boolean): Flow<Told> {
            followed += method to payload
            return flowOf(*events.toTypedArray())
        }

        override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
        override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
        override suspend fun fetch(resource: JsonObject, into: File): Boolean = false
    }

    private val running = Told.Value(buildJsonObject {
        put("type", "snapshot")
        putJsonObject("snapshot") {
            put("status", "running")
            put("history", "")
            put("sequence", 1)
        }
    })
    private val exited = Told.Value(buildJsonObject {
        put("type", "exited")
        put("exitCode", 0)
    })

    @Test
    fun `a script runs once with the project's environment and the page moves on when its shell ends`() = runBlocking {
        val machine = Machine(listOf(running, exited))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val launch = launchOf(ScriptRun("s", "Dev", "pnpm dev", "play", stopOnSettle = true), "/work/app", "/work/tree")
            var left = 0
            val session = TerminalSession(machine, TerminalPlace("thread-1", "/work/tree", "/work/tree"), "term-1", scope, launch)
            session.onExit = { left++ }
            session.resizeForTest(80, 24)
            withTimeout(5_000) { while (machine.asked.none { it.first == "terminal.close" }) delay(10) }
            val attach = machine.followed.single().second
            assertEquals(mapOf("T3CODE_PROJECT_ROOT" to "/work/app", "T3CODE_WORKTREE_PATH" to "/work/tree"), attach["env"]!!.jsonObject.mapValues { it.value.jsonPrimitive.content })
            assertEquals("true", attach["stopOnSettle"]!!.jsonPrimitive.content)
            assertEquals(listOf(" pnpm dev\r"), machine.asked.filter { it.first == "terminal.write" }.map { it.second["data"]!!.jsonPrimitive.content })
            assertEquals(1, left)
            assertEquals("term-1", previousLive(listOf(TerminalInfo("term-1", "", "running", false), TerminalInfo("term-3", "", "running", false)), "term-2"))
        } finally {
            scope.cancel()
        }
    }
}
