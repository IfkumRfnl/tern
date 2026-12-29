package dev.terncode.feature.issues

import dev.terncode.calls.Answer
import dev.terncode.calls.Grants
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.design.page.here
import dev.terncode.feature.pulls.Pick
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IssueWritesTest {
    private class Machine : MachineCalls {
        val sent = ArrayList<String>()
        val answer = CompletableDeferred<Answer>()

        /** What the tracker has; null: it cannot be read. */
        var labels: List<String>? = emptyList()
        val updates = ArrayList<JsonObject>()
        override val environmentId = "e"
        override val name = "Test machine"
        override val online = MutableStateFlow(true)
        override val config = MutableStateFlow(JsonObject(emptyMap()))
        override val grants = MutableStateFlow(Grants.ALL)
        override fun follow(method: String, payload: JsonObject, again: Boolean): Flow<Told> = emptyFlow()
        override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
        override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
        override suspend fun fetch(resource: JsonObject, into: File): Boolean = false

        override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer = when (method) {
            "issues.detail" -> labels?.let { l -> Answer.Given(Json.parseToJsonElement("""{"writable":true,"viewerPermissions":{"comment":true},"title":"Broken","labels":[${l.joinToString { "{\"name\":\"$it\"}" }}]}""")) } ?: Answer.None
            "issues.update" -> Answer.Given(JsonObject(emptyMap())).also { updates += payload }
            "issues.comment" -> answer.also { sent += method }.await()
            else -> Answer.None
        }
    }

    @Test
    fun `a comment goes once and is kept when it fails, and a session that may not write is offered none`() = runBlocking {
        val machine = Machine()
        val model = IssueModel(machine, IssueKey(IssueScope("e", "p", "github", "", "o/r"), "7"), {}, Dispatchers.Unconfined)
        withTimeout(5_000) { while (model.issue.here == null) delay(5) }
        model.unsent["commentnull"] = "Same here"
        val told = ArrayList<String?>()
        repeat(2) { model.comment("Same here", null) { told += it } }
        machine.answer.complete(Answer.None)
        assertEquals(1, machine.sent.size)
        assertEquals(2, told.filterNotNull().size, "both hear that it was not taken")
        assertEquals("Same here", model.unsent["commentnull"])

        // The failed one has the issue read again.
        withTimeout(5_000) { while (model.busy) delay(5) }
        assertTrue(model.issue.here!!.may("comment"))
        machine.grants.value = Grants.of(Json.parseToJsonElement("""{"authenticated":true,"scopes":["orchestration:read"],"auth":{}}"""))
        assertFalse(model.issue.here!!.may("comment"))
        model.close()
    }

    @Test
    fun `a label is changed in what the tracker has now, and nothing is written when that cannot be read`() = runBlocking {
        val machine = Machine().apply { labels = listOf("bug", "old") }
        val model = IssueModel(machine, IssueKey(IssueScope("e", "p", "github", "", "o/r"), "7"), {}, Dispatchers.Unconfined)
        withTimeout(5_000) { while (model.issue.here == null) delay(5) }
        fun pick(name: String, on: Boolean) = Label(name, "").let { Pick(name, it, name) } to on
        // Somebody else adds one while the picker is open.
        machine.labels = listOf("bug", "old", "theirs")
        model.labels(listOf(pick("mine", true), pick("old", false)))
        withTimeout(5_000) { while (machine.updates.isEmpty()) delay(5) }
        assertEquals("""["bug","theirs","mine"]""", machine.updates.single()["labels"].toString())
        withTimeout(5_000) { while (model.busy) delay(5) }
        machine.labels = null
        model.labels(listOf(pick("mine", true)))
        withTimeout(5_000) { while (model.busy) delay(5) }
        assertEquals(1, machine.updates.size)
        model.close()
    }
}
