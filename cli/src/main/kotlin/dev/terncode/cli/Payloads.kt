package dev.terncode.cli

import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

fun newId(prefix: String) = "$prefix-${UUID.randomUUID()}"

/** The flags the official mobile client sends on a thread subscription. */
data class ThreadFlags(
    val bounded: Boolean = true,
    val deferredWork: Boolean = true,
    val compactTurnItems: Boolean = true,
    val compactIds: Boolean = true,
    val dedupedBodies: Boolean = true,
    val completionMarker: Boolean = true,
)

/** Request payloads, as the official client builds them. */
object Payloads {
    const val DISPATCH = "orchestration.dispatchCommand"
    const val THREAD = "orchestration.subscribeThread"
    const val SHELL = "orchestration.subscribeShell"
    const val CONFIG = "subscribeServerConfig"

    private val model = buildJsonObject { put("instanceId", "ternFake"); put("model", "tern-fast") }

    /** `packages/client-runtime/src/rpc/session.ts` with the options of `apps/mobile/src/connection/runtime.ts`. */
    val config = flags("usageLimitSources", "hostPressure", "usageLimitsCommand", "providerCatalogsOnDemand",
        "providerCatalogDigests", "providerStatusDeltas", "workspaceSnapshotsOnDemand")

    fun shell(after: Long? = null, omitIdle: Boolean = true, omitSettled: Boolean = true, httpFallback: Boolean = false) = buildJsonObject {
        if (after != null) put("afterSequence", after)
        if (httpFallback) put("httpSnapshotFallback", true)
        if (omitIdle) put("omitIdleSubagents", true)
        if (omitSettled) put("omitOlderSettled", true)
        put("requestCompletionMarker", true)
    }

    fun thread(threadId: String, after: Long? = null, flags: ThreadFlags = ThreadFlags()) = buildJsonObject {
        put("threadId", threadId)
        if (after != null) put("afterSequence", after)
        if (flags.completionMarker) put("requestCompletionMarker", true)
        if (flags.bounded) put("acceptBoundedSnapshot", true)
        if (flags.deferredWork) put("acceptDeferredWork", true)
        if (flags.compactTurnItems) put("acceptCompactTurnItems", true)
        if (flags.compactIds) put("acceptCompactIds", true)
        if (flags.dedupedBodies) put("acceptDedupedBodies", true)
    }

    fun createThread(threadId: String, projectId: String, title: String) = command("thread.create", threadId) {
        created(); put("projectId", projectId); put("title", title); put("modelSelection", model)
        put("runtimeMode", "approval-required"); put("interactionMode", "default"); put("branch", JsonNull); put("worktreePath", JsonNull)
    }

    fun send(threadId: String, text: String, mode: JsonObject = mode("start_immediately"), ids: Pair<String, String>? = null) =
        command("message.dispatch", threadId, ids?.first ?: newId("cmd")) {
            created(); put("messageId", ids?.second ?: newId("msg")); put("text", text); put("attachments", JsonArray(emptyList()))
            put("modelSelection", model); put("dispatchMode", mode)
        }

    fun mode(type: String, targetRunId: String? = null) = buildJsonObject {
        put("type", type)
        if (targetRunId != null) put("targetRunId", targetRunId)
    }

    fun interrupt(threadId: String, runId: String) = command("run.interrupt", threadId) { put("runId", runId) }

    fun approve(threadId: String, requestId: String, decision: String) =
        command("runtime-request.respond", threadId) { put("requestId", requestId); put("decision", decision) }

    fun answer(threadId: String, requestId: String, answers: Map<String, String>) = command("runtime-request.respond", threadId) {
        put("requestId", requestId)
        putJsonObject("answers") { answers.forEach { (k, v) -> put(k, v) } }
    }

    fun simple(type: String, threadId: String, extra: JsonObjectBuilder.() -> Unit = {}) = command(type, threadId, body = extra)

    private fun command(type: String, threadId: String, commandId: String = newId("cmd"), body: JsonObjectBuilder.() -> Unit) = buildJsonObject {
        put("type", type); put("commandId", commandId); put("threadId", threadId)
        body()
    }

    private fun JsonObjectBuilder.created() { put("createdBy", "user"); put("creationSource", "mobile") }

    private fun flags(vararg names: String) = buildJsonObject { names.forEach { put(it, true) } }
}
