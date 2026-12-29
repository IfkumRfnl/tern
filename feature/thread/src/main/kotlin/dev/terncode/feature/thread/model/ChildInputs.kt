// Ported from T3 Code packages/client-runtime/src/state/threadShell.ts (isChildRunLive, subagentRequest, sideChatRequest,
// asksParent, childThreadInputsAtomFamily, childThreadInputsTitle) and the child-input pill of
// apps/mobile/src/features/threads/ThreadDetailScreen.tsx, at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.ShellThread

/** A thread under this one that waits for the user. [approval]: for a decision, not for an answer. */
data class AskingChild(val threadId: String, val title: String, val approval: Boolean, val sideChat: Boolean)

/** The bar that leads to the first child that asks: "Subagent needs input", and in words "Open question from …". */
data class ChildInputBar(val label: String, val spoken: String, val threadId: String, val title: String)

object ChildInputs {
    private val LIVE = setOf(RunStatus.Preparing, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)

    /**
     * The subagents and side chats under [parentId], at any depth, that ask something, in the order of the rows. A task
     * delegated to another machine (`delegatedFrom`) is left out: its row is on that machine.
     */
    fun of(threads: List<ShellThread>, parentId: String): List<AskingChild> {
        val children = HashMap<String, MutableList<ShellThread>>()
        for (t in threads) {
            val parent = t.lineage?.parentThreadId ?: continue
            if (t.lineage?.relationshipToParent == "subagent" || t.lineage?.sideChat == true) children.getOrPut(parent) { ArrayList() } += t
        }
        val seen = hashSetOf(parentId)
        val pending = ArrayDeque(listOf(parentId))
        val asking = ArrayList<AskingChild>()
        while (pending.isNotEmpty()) {
            for (t in children[pending.removeFirst()].orEmpty()) {
                if (!seen.add(t.id)) continue
                pending += t.id
                if (asksParent(t)) asking += AskingChild(t.id, t.title, hasApproval(t), t.lineage?.sideChat == true)
            }
        }
        return asking
    }

    /** `asksParent`: a subagent's question while its run lives, or anything a side chat asks. */
    fun asksParent(t: ShellThread): Boolean = subagentAsks(t) || sideChatAsks(t)

    private fun kind(t: ShellThread): String? = t.pendingRuntimeRequest?.kind?.takeIf { it != "auth_refresh" }

    /** Provider-native subagents ask on their parent, so they are skipped. */
    private fun subagentAsks(t: ShellThread): Boolean {
        if (kind(t) == null || t.lineage?.relationshipToParent != "subagent") return false
        return t.creationSource != "provider" && isChildRunLive(t)
    }

    private fun sideChatAsks(t: ShellThread): Boolean = kind(t) != null && t.lineage?.sideChat == true

    /** An async question outlives the run; once that run ends nobody waits for the answer. Older servers send no activity run. */
    fun isChildRunLive(t: ShellThread): Boolean = if (t.activityRunSent) t.activityRunStatus != null else t.status in LIVE

    /** `hasPendingApprovals` of the row: a request that is no question. */
    private fun hasApproval(t: ShellThread): Boolean = t.pendingRuntimeRequest?.kind.let { it != null && it != "user_input" && it != "auth_refresh" }

    /** `childThreadInputsTitle`. */
    fun title(children: List<AskingChild>): String {
        val approvals = children.count { it.approval }
        val need = when (approvals) {
            0 -> "input"
            children.size -> "approval"
            else -> "you"
        }
        val sideChats = children.count { it.sideChat }
        val count = children.size
        if (count == 1) return (if (sideChats == 1) "Side chat" else "Subagent") + " needs $need"
        val kind = when (sideChats) {
            count -> "side chats"
            0 -> "subagents"
            else -> "threads"
        }
        return "$count $kind need $need"
    }

    /** The pill for [children]; it opens the first. Null when none asks. */
    fun bar(children: List<AskingChild>): ChildInputBar? {
        val first = children.firstOrNull() ?: return null
        val name = first.title.ifEmpty { "Untitled thread" }
        return ChildInputBar(title(children), if (first.approval) "Open approval from $name" else "Open question from $name", first.threadId, name)
    }
}
