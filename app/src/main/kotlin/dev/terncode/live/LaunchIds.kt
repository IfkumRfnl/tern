// `wasLaunchThreadIdTaken` is ported from T3 Code packages/client-runtime/src/errors/orchestration.ts at 0712a043 (#49292)
// (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A thread that T3 launches is named by the phone; another thread may already have that name. */
internal object LaunchIds {
    /**
     * The machine made nothing: the thread id belongs to another thread, so the launch goes again under a new one. Only the
     * launch's own error says so; a resend of the same command is answered from its receipt and never comes here.
     */
    fun taken(answer: Answer): Boolean =
        answer is Answer.Refused && answer.tag == LAUNCH_ERROR && answer.error?.get("threadIdTaken") == JsonPrimitive(true)

    /** The same launch under [threadId], as a new command: the refused one made nothing. */
    fun renewed(payload: JsonObject, threadId: String, commandId: String = "command-${UUID.randomUUID()}"): JsonObject =
        JsonObject(payload + mapOf("threadId" to JsonPrimitive(threadId), "commandId" to JsonPrimitive(commandId)))

    fun newThreadId(): String = "thread-${UUID.randomUUID()}"

    private const val LAUNCH_ERROR = "OrchestrationV2ThreadLaunchError"
}
