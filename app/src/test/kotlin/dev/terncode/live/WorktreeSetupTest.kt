package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.feature.cards.SetupPhase
import dev.terncode.feature.cards.StageState
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.thread.ThreadState
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A thread's worktree: how its setup reads, and "Work locally", which sends the message again only when the setup is really off. */
class WorktreeSetupTest {
    @TempDir
    lateinit var directory: Path
    private var rig: Rig? = null

    @AfterEach
    fun close() {
        rig?.close()
    }

    private class Machine(private val cancels: Answer) : MachineCalls {
        val asked = ArrayList<String>()
        override val environmentId = "env"
        override val name = "Sandbox"
        override val online: StateFlow<Boolean> = MutableStateFlow(true)
        override val config: StateFlow<JsonObject> = MutableStateFlow(JsonObject(emptyMap()))
        override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer = cancels.also { asked += method }
        override fun follow(method: String, payload: JsonObject, again: Boolean): Flow<Told> = emptyFlow()
        override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
        override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
        override suspend fun fetch(resource: JsonObject, into: File) = false
    }

    private fun state(vararg texts: String): ThreadState {
        val rig = Rig(directory.toFile()).also { rig = it }.live(PlayedMachine.row("t"))
        var state = ThreadState.EMPTY
        rig.onSync { rig.machine.hub.watch("t") { s, _ -> state = s } }
        rig.until("looked at") { "t" in rig.played.threads }
        val items = texts.mapIndexed { i, text -> """{"id":"i$i","threadId":"t","ordinal":$i,"status":"completed","updatedAt":"2026-06-20T00:00:00.000Z","type":"user_message","messageId":"m$i","text":"$text","attachments":[{"type":"file","id":"a$i","name":"a.txt","mimeType":"text/plain","sizeBytes":3}]}""" }
        val visible = texts.indices.joinToString(",") { """{"position":$it,"visibility":"local","sourceThreadId":"t","sourceItemId":"i$it","item":${items[it]}}""" }
        rig.played.thread(
            "t",
            """{"kind":"snapshot","snapshotSequence":5,"projection":{"thread":{"id":"t","projectId":"p","title":"T t","modelSelection":{"instanceId":"ternFake","model":"tern-deep"},"runtimeMode":"approval-required","interactionMode":"default","createdAt":"2026-06-01T00:00:00.000Z","updatedAt":"2026-06-20T00:00:00.000Z"},"runs":[{"id":"r1","threadId":"t","ordinal":1,"status":"preparing","requestedAt":"2026-06-20T00:00:00.000Z"}],"messages":[],"runtimeRequests":[],"turnItems":[${items.joinToString(",")}],"visibleTurnItems":[$visible],"updatedAt":"u"},"hasMoreHistory":false}""",
            PlayedMachine.SYNCED,
        )
        rig.until("read") { state.data?.items?.isNotEmpty() == true }
        return state
    }

    private fun cancelled(yes: Boolean) = Answer.Given(buildJsonObject { put("cancelled", yes) })

    @Test
    fun `work locally sends the same message in the project's folder once the setup is off, and nothing when it is not`() {
        val state = state("Fix the tide table")
        assertTrue(WorkLocally.canStart(state))
        val sent = ArrayList<Pair<JsonObject, OutgoingMessage>>()
        val there = ArrayList<ThreadKey>()
        fun start(answer: Answer) = runBlocking { WorkLocally(Machine(answer), ThreadKey("env", "t")) { _, payload, message -> sent += payload to message }.start(state) { there += it } }
        assertNotNull(start(cancelled(false)))
        assertNotNull(start(Answer.None))
        assertTrue(sent.isEmpty() && there.isEmpty())
        assertNull(start(cancelled(true)))
        val (payload, message) = sent.single()
        assertEquals("""{"type":"root"}""", payload["workspaceStrategy"].toString())
        assertEquals("p" to "approval-required", payload.getValue("projectId").jsonPrimitive.content to payload.getValue("runtimeMode").jsonPrimitive.content)
        assertEquals("tern-deep", payload.getValue("modelSelection").jsonObject.getValue("model").jsonPrimitive.content)
        val first = payload.getValue("initialMessage").jsonObject
        assertEquals("Fix the tide table" to message.id, first.getValue("text").jsonPrimitive.content to first.getValue("messageId").jsonPrimitive.content)
        assertTrue("\"id\":\"a0\"" in first["attachments"].toString())
        assertEquals(there.single().threadId, payload.getValue("threadId").jsonPrimitive.content)
        assertTrue(there.single().threadId != "t")
    }

    @Test
    fun `a thread with a past is not begun again from one of its messages`() = assertFalse(WorkLocally.canStart(state("One", "Two")))

    @Test
    fun `a setup reads with its times, and is told of at the end only when something is left to see`() {
        fun view(phase: String, script: String) = SetupLines.view(
            Json.parseToJsonElement(
                """{"threadId":"t","phase":"$phase","startedAt":"2026-06-20T00:00:00.000Z","endedAt":null,"setupScript":{"name":"Install"},"error":null,"sequence":3,"stages":[{"id":"checkout","status":"done","startedAt":"2026-06-20T00:00:00.000Z","endedAt":"2026-06-20T00:00:02.000Z","percent":100,"detail":null,"tail":[]},{"id":"setup-script","status":"$script","startedAt":"2026-06-20T00:00:02.000Z","endedAt":null,"percent":null,"detail":null,"tail":["a","b","c","d","e"]},{"id":"agent","status":"pending","startedAt":null,"endedAt":null,"percent":null,"detail":null,"tail":[]}]}""",
            ),
        )
        val now = view("running", "running")
        assertEquals(SetupPhase.Running, now.phase)
        assertEquals(listOf("Check out files", "Install"), now.stages.map { it.title })
        assertEquals(2_000L, now.stages[0].to - now.stages[0].from)
        assertEquals(StageState.Running to listOf("b", "c", "d", "e"), now.stages[1].let { it.state to it.tail })
        assertEquals("Background setup is still running: Install", SetupLines.after(now)?.label)
        assertEquals("Worktree ready, setup script failed", SetupLines.after(view("done", "failed"))?.label)
        assertNull(SetupLines.after(view("done", "done")))
    }
}
