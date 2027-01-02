// What a captain's thread shows and says is ported from T3 Code packages/client-runtime/src/state/captain.ts
// (isShownByCaptain, awaitsReply, captainActivity, captainStatus) at 74f824eee (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.CaptainCounts
import dev.terncode.protocol.model.CommandExecutionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ErrorItem
import dev.terncode.protocol.model.FeedbackRequestItem
import dev.terncode.protocol.model.FileChangeItem
import dev.terncode.protocol.model.FileSearchItem
import dev.terncode.protocol.model.HandoffItem
import dev.terncode.protocol.model.HandoffRequestItem
import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.LinkRequestItem
import dev.terncode.protocol.model.NotificationItem
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.SecretRequestItem
import dev.terncode.protocol.model.SystemNoticeItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.protocol.model.WebSearchItem
import kotlinx.serialization.json.JsonObject

/** A captain's thread is a conversation: what the user wrote and what the captain sent them. Its own work stays out of sight. */
object CaptainChat {
    /** [since]: when the thread became a captain, in ms. What was there before stays as it was. */
    fun shows(item: TurnItem, since: Long, runs: List<Run>): Boolean {
        if ((millis(item.startedAt) ?: millis(item.updatedAt) ?: 0) < since) return true
        return when (item) {
            is UserMessageItem -> item.createdBy == "user"
            is DynamicToolItem -> isSaid(item)
            is SystemNoticeItem -> item.id.startsWith(ROLE) && item.status != ItemStatus.Cancelled
            // A new session of the same model is the captain's own affair.
            is HandoffItem -> Handoffs.of(item, runs).let { h -> h.from.any { it != h.to } }
            is ErrorItem, is FeedbackRequestItem, is HandoffRequestItem, is LinkRequestItem, is InterruptRequestItem, is SecretRequestItem -> true
            else -> false
        }
    }

    /**
     * What stands below the conversation: with its work hidden, this alone says that the captain is at it, from the user's
     * message until the last of its threads is done. Null when there is nothing to say.
     */
    fun line(items: List<TurnItem>, since: Long, runs: List<Run>, counts: CaptainCounts): StatusLine? {
        val awaiting = awaitsReply(items, since, runs)
        val (mark, label) = when {
            runs.any { it.status in AT_WORK } -> LineMark.Captain to (activity(items) ?: if (awaiting) "Writing a reply" else "Working")
            awaiting -> LineMark.CaptainSilent to "The captain stopped without answering."
            else -> (if (counts.needsUser) LineMark.CaptainAsks else LineMark.Captain) to counts.words.ifEmpty { return null }
        }
        return StatusLine(StatusLine.CAPTAIN, mark, label, "Open the captain's threads, $label", "", "", LineOrder.Dismiss)
    }

    /** The last thing said was the user's, and to the agent: not by a schedule, and no `/compact`. */
    internal fun awaitsReply(items: List<TurnItem>, since: Long, runs: List<Run>): Boolean {
        for (item in items.asReversed()) {
            if (!shows(item, since, runs)) continue
            when (item) {
                is UserMessageItem -> if (item.scheduledTaskId == null && !UserSays.isCompactCommand(item)) return true
                is DynamicToolItem -> return false
                is SystemNoticeItem -> if (item.captainThread == null) return false
                else -> Unit
            }
        }
        return false
    }

    /** What the captain does with its threads right now. */
    internal fun activity(items: List<TurnItem>): String? {
        // A marker of what happened to its threads belongs to no turn and can stand in the middle of one.
        val run = items.lastOrNull { it !is SystemNoticeItem }?.runId
        for (item in items.asReversed()) {
            if (item is SystemNoticeItem) continue
            if (item.runId != run) return null
            when (item) {
                is UserMessageItem, is NotificationItem, is CommandExecutionItem, is FileChangeItem, is FileSearchItem, is WebSearchItem -> return null
                is DynamicToolItem -> return if (isSaid(item)) null else words(item)
                else -> Unit
            }
        }
        return null
    }

    private fun isSaid(item: DynamicToolItem) = toolPiece(item) is Piece.Sent

    private fun words(item: DynamicToolItem): String? {
        val input = item.input?.let { runCatching { it.parse() as? JsonObject }.getOrNull() }
        return when (T3Tools.wordsOf(item.toolName, input)?.summary) {
            "delegate" -> "Starting a thread"
            "thread-send" -> "Messaging a thread"
            "task-status", "thread-read", "thread-wait" -> "Checking on a thread"
            "task-cancel", "thread-interrupt" -> "Stopping a thread"
            else -> null
        }
    }

    /** T3 `CAPTAIN_ROLE_ITEM_PREFIX`. */
    private const val ROLE = "turn-item:captain-role:"
    private val AT_WORK = setOf(RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting)
}
