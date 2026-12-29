// What the background-work sheet lists follows T3 Code apps/mobile/src/features/threads/ThreadBackgroundWorkSheet.tsx and
// packages/client-runtime/src/threadPullRequests.ts (pullRequestAuthorPriority) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.PullPhase
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.TurnItem

/** A subagent at work: how it stands, or what it asks ([asks]), what it said last, and since when. [link] opens its thread. */
data class AgentWork(val id: String, val title: String, val status: String?, val asks: Boolean, val progress: String?, val since: Long, val link: String?)

/** A command, a monitor or another task. [title] is null where the [command] says it all; [liveItem]: the item whose output comes in now. */
data class CommandWork(val id: String, val title: String?, val command: String, val needsUser: Boolean, val since: Long, val liveItem: String?)

/** A pull request the thread watches; [url] is empty for one whose link is not there. */
data class WatchedPull(
    val id: String,
    val title: String,
    val repository: String = "",
    val url: String = "",
    val phase: PullPhase? = null,
    val added: Int = 0,
    val removed: Int = 0,
    /** "Conflicts with main", "Changes requested", "Approved". */
    val note: String? = null,
    val conflict: Boolean = false,
    /** "passing", "failing" or "pending". */
    val checks: String? = null,
    val priority: Int = Int.MAX_VALUE,
) {
    companion object {
        const val TASK = "pull-request-watch:"

        /** `pullRequestWatchTaskId`. */
        fun taskId(host: String, repository: String, number: Int): String = "$TASK${host.lowercase()}/${repository.lowercase()}#$number"

        /** `pullRequestAuthorPriority`: what its author has to look at first. */
        fun priorityOf(open: Boolean, conflict: Boolean, review: String?, checks: String?, draft: Boolean): Int = when {
            !open -> 6
            conflict -> 0
            review == "changes-requested" -> 1
            checks == "failing" -> 2
            draft -> 3
            checks == "passing" && review == "approved" -> 5
            else -> 4
        }
    }
}

/** The three parts of the sheet, each in its order. */
data class BackgroundList(val agents: List<AgentWork> = emptyList(), val work: List<CommandWork> = emptyList(), val pulls: List<WatchedPull> = emptyList()) {
    val isEmpty: Boolean get() = agents.isEmpty() && work.isEmpty() && pulls.isEmpty()

    companion object {
        /** [asking]: the children that wait for the user; [pulls]: the watched ones by their task's id. */
        fun of(tasks: List<BackgroundWork>, items: List<TurnItem>, records: List<Subagent>, asking: List<AskingChild>, pulls: List<WatchedPull>): BackgroundList {
            if (tasks.isEmpty()) return BackgroundList()
            val byId = tasks.associateBy { it.id }
            val watched = pulls.associateBy { it.id }
            val agents = ArrayList<AgentWork>()
            val work = ArrayList<CommandWork>()
            val watches = ArrayList<WatchedPull>()
            for (row in Lifecycle.rows(tasks)) {
                val task = byId[row.id] ?: continue
                when {
                    row.id.startsWith(WatchedPull.TASK) -> watches += watched[row.id] ?: WatchedPull(row.id, row.label)
                    row.kind == "subagent" -> agents += agent(row, itemOf(task, items) as? SubagentItem, records, asking)
                    else -> work += command(row, task, itemOf(task, items) as? CommandExecutionItem)
                }
            }
            return BackgroundList(agents.sortedBy { !it.asks }, work, watches.sortedBy { it.priority })
        }

        private fun agent(row: BackgroundRow, item: SubagentItem?, records: List<Subagent>, asking: List<AskingChild>): AgentWork {
            val card = item?.let { i -> Agents.cardOf(i, records.lastOrNull { it.id == i.subagentId }) }
            val child = row.childThreadId ?: item?.childThreadId
            val ask = child?.let { id -> asking.firstOrNull { it.threadId == id } }
            val title = if (item?.title.isNullOrBlank()) row.label else card!!.title
            return AgentWork(
                row.id, title,
                if (ask != null) (if (ask.approval) "Open approval" else "Open question") else card?.status,
                ask != null, card?.detail?.takeIf { it != title }, card?.since ?: 0L, child?.let { "t3-thread://v1/$it" } ?: card?.link,
            )
        }

        private fun command(row: BackgroundRow, task: BackgroundWork, item: CommandExecutionItem?): CommandWork {
            val command = CommandLabel.display(task.command ?: item?.input.orEmpty()).trim()
            val title = row.label.takeUnless { command.isNotEmpty() && (task.description.isNullOrBlank() || command == it) }
            val live = item?.status == ItemStatus.Running
            return CommandWork(row.id, title, command, row.needsUser, if (live) millis(item?.startedAt) ?: 0L else 0L, item?.id.takeIf { live })
        }

        private fun itemOf(task: BackgroundWork, items: List<TurnItem>): TurnItem? {
            if (task.itemId != null) return items.lastOrNull { it.id == task.itemId }
            val key = task.nativeItemId ?: task.id
            return items.lastOrNull { it.id == key || it.nativeItemRef?.nativeId == key || (it is SubagentItem && it.subagentId == task.id) }
        }
    }
}
