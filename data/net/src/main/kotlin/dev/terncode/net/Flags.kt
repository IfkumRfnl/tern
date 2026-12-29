// What T3's mobile client sends: packages/client-runtime/src/rpc/session.ts, state/threads.ts (makeSubscribeInput),
// state/shell.ts and apps/mobile/src/connection/runtime.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.net

import dev.terncode.sync.OlderCursor
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.ThreadSubscription
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The requests of the socket, with exactly the flags of the official client. */
internal object Flags {
    const val PROTOCOL = "2"
    const val PROTOCOL_HEADER = "x-t3-orchestration-protocol"
    const val CAPABILITIES = "settingsSecretReferences,httpUsageLimitSources"

    const val DISPATCH = "orchestration.dispatchCommand"
    const val THREAD = "orchestration.subscribeThread"
    const val SHELL = "orchestration.subscribeShell"
    const val TURN_ITEM = "orchestration.getTurnItem"
    const val THREAD_DIFF = "orchestration.getFullThreadDiff"
    const val OLDER_SETTLED = "orchestration.getOlderSettledThreads"
    const val CREATE_UPLOAD = "attachments.createUploadUrl"
    const val DELETE_UPLOAD = "attachments.delete"
    const val CREATE_ASSET = "assets.createUrl"
    const val CONFIGURATION = "subscribeServerConfig"

    val configuration: String = buildJsonObject {
        on("usageLimitSources", "hostPressure", "usageLimitsCommand", "providerCatalogsOnDemand", "providerCatalogDigests", "providerStatusDeltas", "discoveryDeltas", "workspaceSnapshotsOnDemand", "omitKeybindings")
    }.toString()

    fun thread(request: ThreadSubscription): String = buildJsonObject {
        put("threadId", request.threadId)
        request.afterSequence?.let { put("afterSequence", it) }
        on("requestCompletionMarker")
        if (request.acceptBounded) on("acceptBoundedSnapshot", "acceptDeferredWork", "acceptCompactTurnItems", "acceptCompactIds")
        on("acceptDedupedBodies")
    }.toString()

    fun shell(request: ShellSubscription): String = buildJsonObject {
        request.afterSequence?.let { put("afterSequence", it) }
        if (request.httpSnapshotFallback) on("httpSnapshotFallback")
        request.knownProjectIdentities?.let { put("knownProjectIdentities", it) }
        if (request.omitIdleSubagents) on("omitIdleSubagents")
        if (request.omitOlderSettled) on("omitOlderSettled")
        on("requestCompletionMarker")
    }.toString()

    fun turnItem(threadId: String, itemId: String): String = buildJsonObject {
        put("threadId", threadId)
        put("itemId", itemId)
    }.toString()

    fun threadDiff(threadId: String, toTurn: Int): String = buildJsonObject {
        put("threadId", threadId)
        put("toTurnCount", toTurn)
    }.toString()

    fun createUpload(upload: Upload): String = buildJsonObject {
        put("type", if (upload.isImage) "image" else "file")
        put("name", upload.name)
        put("mimeType", upload.mime)
        put("sizeBytes", upload.file.length())
    }.toString()

    fun attachment(attachmentId: String, name: String): String = buildJsonObject {
        putJsonObject("resource") {
            put("_tag", "attachment")
            put("attachmentId", attachmentId)
            if (name.isNotBlank()) put("fileName", name.trim().take(255))
        }
    }.toString()

    fun deleteUpload(attachmentId: String): String = buildJsonObject { put("attachmentId", attachmentId) }.toString()

    fun olderSettled(before: OlderCursor, limit: Int): String = buildJsonObject {
        putJsonObject("before") {
            put("settledAt", before.settledAt)
            before.threadId?.let { put("threadId", it) }
        }
        put("limit", limit)
    }.toString()

    private fun JsonObjectBuilder.on(vararg names: String) = names.forEach { put(it, true) }
}
