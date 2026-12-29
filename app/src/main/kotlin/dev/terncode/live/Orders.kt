package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import java.util.UUID
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * A command that is worth something now or never: it goes out once, past the outbox, and the user is told at once what the
 * machine said to it. Null when it was done; else the words for the user.
 */
internal suspend fun MachineCalls.order(type: String, threadId: String, body: JsonObjectBuilder.() -> Unit = {}): String? {
    val payload = buildJsonObject {
        put("type", type)
        put("commandId", "command-${UUID.randomUUID()}")
        put("threadId", threadId)
        body()
    }
    return when (val answer = ask("orchestration.dispatchCommand", payload, ORDER_MILLIS)) {
        is Answer.Given -> null
        is Answer.Refused -> answer.words
        Answer.None -> if (online.value) "$name did not answer: it may have been done" else "Not done: $name is not there"
    }
}

private const val ORDER_MILLIS = 30_000L
