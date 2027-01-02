// T3 Captains. The counts and their words follow T3 Code packages/client-runtime/src/state/captain.ts (captainStatus,
// captainThreadCounts) at 74f824eee (MIT, see NOTICE).
package dev.terncode.protocol.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Since when a thread is a captain, and where its work stands in its own words. */
@Serializable
data class Captain(val promotedAt: String = "", val status: String? = null)

/** What the threads of a captain do. [asks]: the captain itself has a question; [needsYou] and [working] count its threads. */
data class CaptainCounts(val asks: Boolean = false, val needsYou: Int = 0, val working: Int = 0) {
    val needsUser: Boolean get() = asks || needsYou > 0

    /** "Needs your answer · 1 thread needs you · 2 working"; empty when nothing goes on. */
    val words: String
        get() = listOfNotNull(
            "Needs your answer".takeIf { asks },
            if (needsYou == 0) null else if (needsYou == 1) "1 thread needs you" else "$needsYou threads need you",
            if (working == 0) null else if (needsYou > 0) "$working working" else if (working == 1) "1 thread working" else "$working threads working",
        ).joinToString(" · ")
}

object Captains {
    private val QUIET = setOf("auth_refresh", "dynamic_tool_call")

    /** Something of [t]'s own waits for the user. A question outlives the run that asked it. */
    fun asksUser(t: ShellThread): Boolean = t.pendingRuntimeRequest.let { it != null && it.kind !in QUIET } && t.archivedAt == null && t.deletedAt == null

    /** Whether [t] is run by the thread [captainId] itself, not by one of its threads. */
    fun isRunBy(t: ShellThread, captainId: String): Boolean =
        t.lineage?.parentThreadId == captainId && t.lineage?.relationshipToParent == "subagent" && t.lineage?.workflowStep != true && t.deletedAt == null

    /** The machine and the thread above [t], which is on [environmentId]: the one that started it, took it over or is chatted beside. */
    fun parentOf(environmentId: String, t: ShellThread): Pair<String, String>? {
        val lineage = t.lineage
        if (lineage?.parentThreadId != null && (lineage.relationshipToParent == "subagent" || lineage.sideChat)) return environmentId to lineage.parentThreadId!!
        return delegatedFrom(t)
    }

    /** T3's `delegatedFrom`: a thread of a linked machine. */
    fun delegatedFrom(t: ShellThread): Pair<String, String>? = fromOf(t)?.let { from -> (from.text("environmentId") ?: return null) to (from.text("threadId") ?: return null) }

    /** The captain on another machine that took [t] over (T3 `linkedCaptainOf`), which the user can always undo. */
    fun linkedCaptain(t: ShellThread): Pair<String, String>? = if (fromOf(t)?.text("claimId") == null) null else delegatedFrom(t)

    private fun fromOf(t: ShellThread): JsonObject? = runCatching { t.delegatedFrom?.parse() as? JsonObject }.getOrNull()

    private fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content

    /** [asking]: the threads below [captain] that need the user. One of its own that waits for them is still running, so it is not counted as working too. */
    fun counts(captain: ShellThread, asking: Collection<ShellThread>): CaptainCounts {
        val held = asking.count { it.activityRunStatus != null && (it.lineage?.parentThreadId == captain.id || delegatedFrom(it)?.second == captain.id) }
        return CaptainCounts(captain.pendingRuntimeRequest?.kind == "user_input", asking.size, maxOf(0, (captain.runningSubagentCount ?: 0) - held))
    }

    /** Whether the user can take [t] back from the captain [captainId]: it runs it itself, and not as a part of its provider's own work (T3 `canRemoveFromCaptain`). */
    fun canLeave(t: ShellThread, captainId: String): Boolean = linkedCaptain(t)?.second == captainId || isRunBy(t, captainId) && t.creationSource != "provider"
}
