package dev.terncode.feature.pulls

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.words
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What is written for a host goes there once, and is not lost when it does not arrive. */
class PullWritesTest {
    private class Machine : MachineCalls {
        val sent = ArrayList<String>()
        var answer = CompletableDeferred<Answer>()
        override val environmentId = "e"
        override val name = "Test machine"
        override val online = MutableStateFlow(true)
        override val config = MutableStateFlow(JsonObject(emptyMap()))
        override fun follow(method: String, payload: JsonObject, again: Boolean): Flow<Told> = emptyFlow()
        override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = Answer.None
        override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = Answer.None
        override suspend fun fetch(resource: JsonObject, into: File): Boolean = false

        override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer {
            if (method != "pullRequests.comment") return Answer.None
            sent += payload.words("body")
            return answer.await()
        }
    }

    @Test
    fun `a comment goes once however often it is sent, and its words stay until they were taken`() {
        val machine = Machine()
        val model = PullModel(machine, PullKey("e", "p", "github.com", "o/r", 7), {}, main = Dispatchers.Unconfined)
        val told = ArrayList<String?>()
        model.unsent["comment"] = "Look at the lock"
        model.comment("Look at the lock") { told += it }
        model.comment("Look at the lock") { told += it }
        assertEquals(listOf("Look at the lock"), machine.sent)
        assertEquals(listOf<String?>(STILL), told)

        // The connection went: nobody knows whether it arrived, so it is neither sent again nor forgotten.
        machine.answer.complete(Answer.None)
        assertEquals(1, machine.sent.size)
        assertNotNull(told.last())
        assertEquals("Look at the lock", model.unsent["comment"])

        // Sent by the user again, and taken; what was written meanwhile is another comment.
        machine.answer = CompletableDeferred()
        model.comment("Look at the lock") { told += it }
        model.unsent["comment"] = "Look at the lock, please"
        machine.answer.complete(Answer.Given(JsonObject(emptyMap())))
        assertNull(told.last())
        assertEquals("Look at the lock, please", model.unsent["comment"])
        model.close()
    }
}
