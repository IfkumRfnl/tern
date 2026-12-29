// Ported from T3 Code packages/contracts/src/orchestrationV2.ts (missingWorkspacePath) and
// apps/mobile/src/features/threads/useThreadWorkspace.ts (useMissingWorkspace, useCanMoveThreadWorkspace) at 2fe9f932
// (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.protocol.model.ShellThread
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** A thread whose folder is gone, as its last failure says: where it was, and what the phone may do about it. */
internal data class Missing(
    val path: String,
    /** The thread works in its project's own folder, not a worktree: the project's folder is what changes. */
    val changeProject: Boolean,
    /** The failure it is about: a new one is checked anew. */
    val failure: String,
    val canMove: Boolean,
)

internal object MissingWorkspace {
    private const val PREFIX = "This thread's workspace folder no longer exists or is not a directory: "
    private const val LEGACY_SUFFIX = ". Restore the folder at this path before retrying."

    /** T3 `missingWorkspacePath`: the folder a "workspace missing" failure names, else null. */
    fun pathOf(message: String?): String? {
        if (message == null || !message.startsWith(PREFIX)) return null
        val cwd = message.substring(PREFIX.length)
        return if (cwd.endsWith(LEGACY_SUFFIX)) cwd.dropLast(LEGACY_SUFFIX.length) else cwd
    }

    /** T3 `useMissingWorkspace` before its check: null unless the thread's own folder is the one the failure names. */
    fun of(thread: ShellThread, projectRoot: String, calls: MachineCalls): Missing? {
        val cwd = thread.worktreePath ?: projectRoot.ifEmpty { null } ?: return null
        if (pathOf(thread.lastError) != cwd) return null
        val scratch = calls.config.value.text("scratchWorkspaceRoot")?.trimEnd('/', '\\')
        val isScratch = scratch != null && projectRoot.trimEnd('/', '\\') == scratch
        return Missing(cwd, thread.worktreePath == null && !isScratch, thread.latestRunId ?: thread.id, canMove(thread, calls))
    }

    /** T3 `MissingWorkspaceCard.canMove`: the machine moves workspaces, this session may, and the thread may leave its folder. */
    private fun canMove(thread: ShellThread, calls: MachineCalls): Boolean {
        val handoff = thread.handoff?.let { runCatching { it.parse() }.getOrNull() }
        return calls.grants.value.may("threads.moveWorkspace") &&
            calls.config.value.at("environment", "capabilities").flag("threadWorkspaceMoves") &&
            thread.archivedAt == null &&
            thread.lineage?.relationshipToParent != "subagent" &&
            (handoff == null || handoff.text("state") == "failed")
    }

    /**
     * T3 `workspaceRecovery`: whether the folder is there now. True: it is; false: still gone; null: the check failed, and a
     * failed check, such as on a connection without filesystem read, must not stand in the way.
     */
    suspend fun isThere(calls: MachineCalls, path: String): Boolean? {
        val answer = calls.ask("filesystem.getMetadata", buildJsonObject { putJsonArray("paths") { add(kotlinx.serialization.json.JsonPrimitive(path)) } })
        if (answer !is Answer.Given) return null
        return answer.value.list("entries").firstOrNull().text("kind") == "directory"
    }

    /** `threads.moveWorkspace` to a folder: the project's own folder when [changeProject], else this thread's alone. */
    fun toFolder(threadId: String, path: String, changeProject: Boolean): JsonObject = buildJsonObject {
        put("threadId", threadId)
        putJsonObject("target") {
            put("type", if (changeProject) "project-directory" else "directory")
            put("path", path)
        }
    }
}
