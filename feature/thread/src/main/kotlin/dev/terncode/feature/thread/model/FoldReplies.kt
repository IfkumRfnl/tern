// Ported from T3 Code packages/shared/src/turnFoldReplies.ts, and looksLikeInterimNarration of
// packages/shared/src/orchestrationV2Timeline.ts, at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import dev.terncode.protocol.model.ApprovalRequestItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.FeedbackRequestItem
import dev.terncode.protocol.model.HandoffRequestItem
import dev.terncode.protocol.model.LinkRequestItem
import dev.terncode.protocol.model.ReasoningItem
import dev.terncode.protocol.model.SecretRequestItem
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UserInputRequestItem

/** One settled turn in order, reduced to what decides which replies a fold keeps in sight: T3's `TurnFoldReplyEntry`. */
internal sealed interface FoldReply {
    /** [async]: a note sent beside the turn (`delivery`), which is never its answer. */
    class Assistant(val id: String, val text: String, val phase: String? = null, val async: Boolean = false) : FoldReply

    data object Steer : FoldReply

    /** The run a subagent's end woke, folded into this turn, starts here. */
    data object Wake : FoldReply

    data object QuestionAnswer : FoldReply

    data object InteractivePause : FoldReply

    data object Reasoning : FoldReply

    data class Work(val toolName: String? = null) : FoldReply
}

/**
 * Replies a collapsed turn keeps in sight besides its last one (T3's `selectRetainedTurnFoldAssistantIds`): notes sent beside
 * the turn, the reply before an answered question, the reply a steer responded to, the answer a subagent's wake followed, and
 * the answer a short sign-off followed.
 */
internal object FoldReplies {
    /** How a turn item that is no reply counts between two replies. Anything not listed is work. */
    fun of(item: TurnItem?): FoldReply = when (item) {
        is ReasoningItem -> FoldReply.Reasoning
        is UserInputRequestItem, is ApprovalRequestItem, is SecretRequestItem, is LinkRequestItem, is FeedbackRequestItem, is HandoffRequestItem -> FoldReply.InteractivePause
        is DynamicToolItem -> FoldReply.Work(item.toolName)
        else -> FoldReply.Work()
    }

    fun retained(entries: List<FoldReply>): Set<String> {
        val out = LinkedHashSet<String>()
        for ((index, entry) in entries.withIndex()) {
            if (isAsync(entry)) out += (entry as FoldReply.Assistant).id
            if (entry == FoldReply.QuestionAnswer) {
                val reply = replyBefore(entries, index) { isAsync(it) || toolMatches(it, QUESTION_TOOL) }
                if (reply != null && reply.phase != COMMENTARY) out += reply.id
            }
            if (entry == FoldReply.Steer) steered(entries, index)?.let { out += it }
            if (entry == FoldReply.Wake) replyBefore(entries, index, ::isAsync)?.takeIf { it.phase != COMMENTARY && isSubstantive(it) }?.let { out += it.id }
        }
        signedOff(entries)?.let { out += it }
        return out
    }

    private fun steered(entries: List<FoldReply>, index: Int): String? {
        var crossedPause = false
        val reply = replyBefore(entries, index) {
            if (isAsync(it)) return@replyBefore true
            val pause = it == FoldReply.InteractivePause || it == FoldReply.QuestionAnswer || toolMatches(it, PAUSE_TOOL)
            crossedPause = crossedPause || pause
            pause
        }
        if (reply == null || reply.phase == COMMENTARY) return null
        return reply.id.takeIf { crossedPause || isSubstantive(reply) }
    }

    /** Long enough to be an answer rather than narration between tool calls. */
    private fun isSubstantive(reply: FoldReply.Assistant) = reply.text.trim().let { it.length >= 120 && !isShortInterimNarration(it) }

    private fun isAsync(entry: FoldReply) = entry is FoldReply.Assistant && entry.async

    /**
     * The answer before a short last reply, when nothing but short notes and a few housekeeping tools stand between; a long
     * answer also across one real tool call, such as an edit of the notes.
     */
    private fun signedOff(entries: List<FoldReply>): String? {
        val terminalIndex = entries.indexOfLast { it is FoldReply.Assistant && !it.async }
        val terminal = entries.getOrNull(terminalIndex) as? FoldReply.Assistant ?: return null
        val terminalText = terminal.text.trim()
        if (!isThinReply(terminalText)) return null
        var housekeeping = 0
        var works = 0
        val reply = replyBefore(entries, terminalIndex) {
            if (it == FoldReply.Wake) return@replyBefore true
            if (it is FoldReply.Assistant) return@replyBefore it.async || it.text.trim().length < MIN_ANSWER_LENGTH
            if (toolMatches(it, HOUSEKEEPING_TOOL)) return@replyBefore ++housekeeping <= MAX_HOUSEKEEPING_TOOLS
            it is FoldReply.Work && ++works <= MAX_WORK_AFTER_LONG_ANSWER
        }
        if (reply == null || reply.phase != null) return null
        val text = reply.text.trim()
        if (works > 0 && text.length < LONG_ANSWER) return null
        return reply.id.takeIf { text.length >= terminalText.length * 1.5 && !isShortInterimNarration(text) }
    }

    /** The reply reached by walking back from [index] past reasoning and whatever [skip] accepts. */
    private inline fun replyBefore(entries: List<FoldReply>, index: Int, skip: (FoldReply) -> Boolean): FoldReply.Assistant? {
        for (at in index - 1 downTo 0) {
            val entry = entries[at]
            if (entry == FoldReply.Reasoning || skip(entry)) continue
            return entry as? FoldReply.Assistant
        }
        return null
    }

    private fun toolMatches(entry: FoldReply, pattern: Regex) = entry is FoldReply.Work && entry.toolName != null && pattern.containsMatchIn(entry.toolName)

    private fun isShortInterimNarration(text: String) =
        text.length < 320 && !text.contains("\n\n") && !RICH_STRUCTURE.containsMatchIn(text) && !LIST_ITEM.containsMatchIn(text) && looksLikeInterimNarration(text)

    /** A short sign-off with no headings, code, tables, or real list. */
    private fun isThinReply(text: String) = text.length <= 260 && !RICH_STRUCTURE.containsMatchIn(text) && LIST_ITEM.findAll(text).count() < 2

    /** First-person progress notes such as "Let me check" or "I'm running". English only. */
    fun looksLikeInterimNarration(text: String): Boolean {
        val trimmed = text.trim()
        return INTERIM_START.containsMatchIn(trimmed) && !ANSWER_OPENER.containsMatchIn(trimmed)
    }

    private const val COMMENTARY = "commentary"
    private const val MAX_HOUSEKEEPING_TOOLS = 4
    private const val MIN_ANSWER_LENGTH = 180
    private const val MAX_WORK_AFTER_LONG_ANSWER = 1
    private const val LONG_ANSWER = 400

    private val RICH_STRUCTURE = Regex("(?m)(?:^#{1,6}\\s+\\S|^```|^\\|.+\\|\\s*$)")
    private val LIST_ITEM = Regex("(?m)^\\s*(?:[-*+]|\\d+\\.)\\s+\\S")
    private val QUESTION_TOOL = Regex("(?i)(?:^|[._:/-])(?:askuserquestion|ask_question)$")
    private val PAUSE_TOOL = Regex("(?i)(?:^|[._:/-])(?:askuserquestion|ask_question|request_secret)$")

    /** Tools an agent calls to wait or tidy up after it has already answered. */
    private val HOUSEKEEPING_TOOL = Regex(
        "(?i)(?:^|[._:/-])(?:watch_pull_request|unwatch_pull_request|link_pull_requests?|link_issue|t3_background_wait|taskstop|manage_task|" +
            "t3_preview_close|preview_close|device_close|t3_thread_organize)$",
    )

    private const val VERBS = "check|read|look|inspect|run|search|edit|update|fix|test|verify|start|open|create|write|build|investigate|fetch|pull|" +
        "push|commit|wait|watch|review|compare|trace|find|grep|scan|query|continue|proceed|try|clean|kill|stop"
    private const val GERUNDS = "checking|reading|looking|inspecting|running|searching|editing|updating|fixing|testing|verifying|starting|opening|" +
        "creating|writing|building|investigating|fetching|pulling|pushing|committing|waiting|watching|reviewing|comparing|tracing|finding|" +
        "grepping|scanning|querying|continuing|proceeding|trying|cleaning|killing|stopping"
    private val INTERIM_START = Regex(
        "(?i)^(?:now )?(?:let me|i(?:['’]ll| will| am|['’]m) (?:now |going to )?(?:$VERBS)|i(?:['’]m| am) (?:now |still |currently )?(?:$GERUNDS))\\b",
    )

    /** "Let me" also opens answers and sign-offs, such as "Let me be clear: ..." or "Let me know ...". */
    private val ANSWER_OPENER = Regex(
        "(?i)^(?:now )?let me\\s+(?:just |briefly )?(?:take a (?:moment|second) to )?(?:know|be (?:clear|honest|direct|upfront|explicit)|summari[sz]e|explain|" +
            "clarify|recap|answer|restate|reiterate)\\b",
    )
}
