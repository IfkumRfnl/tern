package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.view.AttachmentMark
import dev.terncode.protocol.model.ApprovalRequestItem
import dev.terncode.protocol.model.AssistantMessageItem
import dev.terncode.protocol.model.Attachment
import dev.terncode.protocol.model.CheckpointItem
import dev.terncode.protocol.model.CompactionItem
import dev.terncode.protocol.model.DynamicToolItem
import dev.terncode.protocol.model.ErrorItem
import dev.terncode.protocol.model.FeedbackRequestItem
import dev.terncode.protocol.model.ForkItem
import dev.terncode.protocol.model.HandoffItem
import dev.terncode.protocol.model.HandoffRequestItem
import dev.terncode.protocol.model.InterruptRequestItem
import dev.terncode.protocol.model.InterruptResultItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.LinkRequestItem
import dev.terncode.protocol.model.NotificationItem
import dev.terncode.protocol.model.ProposedPlanItem
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RuntimeRequest
import dev.terncode.protocol.model.SecretRequestItem
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.SubagentItem
import dev.terncode.protocol.model.SystemNoticeItem
import dev.terncode.protocol.model.ThreadCreatedItem
import dev.terncode.protocol.model.TimelineRow
import dev.terncode.protocol.model.TurnItem
import dev.terncode.protocol.model.UnknownItem
import dev.terncode.protocol.model.UserInputRequestItem
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.markdown.Style
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What one row of the thread is in the timeline. */
internal sealed interface Piece {
    /** The row has a place of its own somewhere else, or none. */
    data object Hidden : Piece

    /** [says]: who it is from and the words people see; [dividers] stand above it. */
    class User(val item: UserMessageItem, val says: UserSays = UserSays.of(item), val dividers: List<Divider> = Dividers.above(item)) : Piece {
        /** The model or effort it changed to, for the note under it. */
        val switched: String? = Dividers.switchOf(item)
    }

    class Prose(val item: AssistantMessageItem) : Piece

    class Plan(val item: ProposedPlanItem) : Piece

    class Work(val step: Step) : Piece

    /** [folds]: it goes behind the fold of its run when that settles; the others stay in sight. */
    class Note(val id: String, val mark: NoteMark, val text: RText, val bad: Boolean = false, val runId: String? = null, val folds: Boolean = false, private val item: TurnItem? = null, val handoff: Handoff? = null, val title: String = "", val divides: Boolean = false) : Piece {
        /** The run it starts can be one that a subagent's end woke. */
        val wake: WakeSource? by lazy(LazyThreadSafetyMode.NONE) { (item as? NotificationItem)?.let(WakeSource::of) }
        val compaction: CompactionItem? get() = item as? CompactionItem
        val error: ErrorItem? get() = item as? ErrorItem

        /**
         * A command that ran beside the turn completed (T3's `isCommandCompletion`): while the run goes on the line stands
         * in the work around it. Null for every other note.
         */
        val step: Step? = (item as? NotificationItem)?.takeIf(::isCommandCompletion)?.let(::noticeStep)

        /** The `/compact` someone sent. */
        val asksCompaction: Boolean get() = item is UserMessageItem && mark == NoteMark.Compact
    }

    class Answers(val id: String, val all: List<Answered>) : Piece

    class Unsupported(val id: String, val name: String) : Piece

    /** What an agent shows: a page of its own making. [heights]: how high it is at some widths. */
    class Shown(val id: String, val runId: String?, val page: PageRef) : Piece

    /** Words an agent sent while it works. [workflow]: the script that a workflow's thread opens with. */
    class Sent(val id: String, val runId: String?, val text: String, val workflow: Boolean = false) : Piece

    /** A helper the agent started: a card of its own, as in T3. [task]: its record; [childThread]: where it works. */
    class Agent(val id: String, val runId: String?, val card: AgentCard, val task: String = "", val childThread: String? = null) : Piece
}

/** Set when the page is an app of an MCP server: it talks with the thread. [csp] and [permissions] as JSON, or empty. */
data class AppRef(val itemId: String, val server: String, val tool: String, val uri: String, val csp: String, val permissions: String)

/** A page that T3 keeps as an attachment. */
data class PageRef(val attachmentId: String, val title: String, val height: Int, val heights: List<Pair<Int, Int>>, val app: AppRef? = null) {
    /** In a frame [width] wide, both in dp. */
    fun heightAt(width: Int): Int {
        if (heights.isEmpty()) return height
        val above = heights.indexOfFirst { it.first >= width }
        val at = when {
            above < 0 -> heights.last().second
            heights[above].first == width || above == 0 -> heights[above].second
            else -> maxOf(heights[above - 1].second, heights[above].second)
        }
        return at.coerceIn(LEAST, MOST)
    }

    companion object {
        const val LEAST = 80
        const val MOST = 2000
    }
}

/** The mapping of T3's turn items, which follows the official feed (`threadActivity.ts`) where the design is silent. */
internal class Pieces(
    private val record: (String) -> RuntimeRequest?,
    private val agent: (String) -> Subagent? = { null },
    /** The helpers T3 started for a run (`app_owned`). */
    private val children: (String?) -> List<Subagent> = { emptyList() },
    /** Why T3 Code compacted in a run on its own (`idleCompaction` of its `/compact`), or null. */
    private val idle: (String?) -> String? = { null },
    /** The first message of a provider's subagent thread, which a workflow's script may be (T3's deriveWorkflowOpening). */
    private val opens: (String) -> Boolean = { false },
    /** Of the thread: they say which model a handoff left where it does not. */
    private val runs: () -> List<Run> = { emptyList() },
) {
    /** The piece of these depends on a record besides the row. */
    fun readsRequests(row: TimelineRow) = row.item is ApprovalRequestItem || row.item is UserInputRequestItem

    /** The piece of these depends on the records of the helpers the agent started. */
    fun readsAgents(row: TimelineRow) = row.item.let { it is SubagentItem || it is DynamicToolItem && it.toolName?.endsWith("delegate_task") == true }

    fun of(row: TimelineRow): Piece {
        val item = row.item
        if (item is DynamicToolItem) toolPiece(item)?.let { return it }
        if (item is DynamicToolItem && delegatedTo(item)) return Piece.Hidden
        if (item is SubagentItem) return Piece.Agent(item.id, item.runId, Agents.cardOf(item, agent(item.subagentId)), item.subagentId, item.childThreadId)
        stepOf(item)?.let { return Piece.Work(it) }
        val piece = message(item) ?: request(item) ?: note(item)
        return if (piece is Piece.Note) Piece.Note(piece.id, piece.mark, piece.text, piece.bad, item.runId, folds(piece.mark, item), item, piece.handoff, piece.title, piece.divides) else piece
    }

    /** What T3 keeps in sight (`itemIsProminent`): what the provider had to say, as "Claude Code blocked Bash", and what ended the run. */
    private fun folds(mark: NoteMark, item: TurnItem) = mark in FOLDING && item !is SystemNoticeItem && !(item is ErrorItem && item.status == ItemStatus.Failed)

    /** The call that handed work to a helper whose card is there: T3 shows the card alone. */
    private fun delegatedTo(item: DynamicToolItem): Boolean {
        if (item.status != ItemStatus.Completed && item.status != ItemStatus.Running) return false
        if (T3Tools.nameOf(item.toolName.orEmpty()) != "delegate_task") return false
        val output = item.output?.text ?: return false
        return children(item.runId).any { it.id.isNotEmpty() && it.id in output }
    }

    private fun message(item: TurnItem): Piece? = when (item) {
        is UserMessageItem -> user(item)
        is AssistantMessageItem -> if (isEmpty(item.text, item.attachments)) Piece.Hidden else Piece.Prose(item)
        is ProposedPlanItem -> if (item.markdown.isBlank()) Piece.Hidden else Piece.Plan(item)
        is CheckpointItem, is InterruptRequestItem -> Piece.Hidden
        is UnknownItem -> Piece.Unsupported(item.id, item.title.orEmpty())
        else -> null
    }

    private fun user(item: UserMessageItem): Piece {
        if (MOVED.matches(item.messageId) && item.linkedSender != null) return divider(item.id, Dividers.moved(item.linkedSender))
        if (isQueued(item)) return Piece.Hidden
        // T3: the script a workflow's thread opens with is its "Workflow started" block, not a message of the user.
        if (opens(item.id) && (item.workflowScript || Workflows.isScript(item.text))) return Piece.Sent(item.id, null, Workflows.opening(item.text), workflow = true)
        if (UserSays.isCompactCommand(item)) return divider(item.id, Dividers.compactCommand())
        val says = UserSays.of(item)
        return if (isEmpty(says.text, item.attachments) && !says.folds) Piece.Hidden else Piece.User(item, says)
    }

    private fun divider(id: String, d: Divider) = Piece.Note(id, d.mark, RText.plain(d.text), d.bad, divides = true)

    /** It waits for the run to end: a chip above the composer until then. */
    private fun isQueued(item: UserMessageItem) = item.inputIntent == "queued_turn" && item.status == ItemStatus.Pending

    private fun isEmpty(text: String, attachments: List<Attachment>) = text.isBlank() && attachments.isEmpty()

    private fun request(item: TurnItem): Piece? = when (item) {
        is ApprovalRequestItem -> approval(item)
        is UserInputRequestItem -> answers(item)
        else -> null
    }

    /** A pending request is a card above the composer; what is left of it is a line. */
    private fun approval(item: ApprovalRequestItem): Piece {
        val record = record(item.requestId)
        val decision = record?.decision
        if (decision == null) return if (isOpen(record) || isActive(item.status)) Piece.Hidden else note(item.id, NoteMark.Info, "Asked for approval", item.prompt)
        val allowed = decision.startsWith("accept")
        val what = item.prompt.orEmpty().ifEmpty { item.appName.orEmpty() }
        val verb = if (allowed) "Allowed" else "Denied"
        val mark = if (allowed) NoteMark.Check else NoteMark.No
        return if (item.requestKind == "command") code(item.id, mark, verb, commandText(what)) else note(item.id, mark, verb, what)
    }

    private fun isOpen(record: RuntimeRequest?) = record?.status == RequestStatus.Pending

    private fun answers(item: UserInputRequestItem): Piece {
        val record = record(item.requestId)
        val tree = record?.answers?.let { safely { it.parse() } } ?: item.questionAnswer?.let { safely { it.parse() } }
        val given = answersIn(tree)
        // T3 QuestionAnswerHistory: the files given with an answer are part of it, also without words.
        val files = filesIn(tree)
        val none = emptyIn(tree)
        val all = item.questions.map { q ->
            val text = given[q.id] ?: if (q.multiSelect && q.required != true && q.id in none) Answered.NONE else ""
            val sent = files[q.id].orEmpty()
            Answered(q.question.ifEmpty { q.header }, Answered.withoutPaths(text, sent), sent)
        }
        if (all.any { it.text.isNotEmpty() || it.files.isNotEmpty() }) return Piece.Answers(item.id, all)
        return if (isOpen(record) || isActive(item.status)) Piece.Hidden else note(item.id, NoteMark.Question, "Asked", item.questions.firstOrNull()?.question)
    }

    private fun note(item: TurnItem): Piece = when (item) {
        is InterruptResultItem -> note(item.id, NoteMark.Stop, item.message.ifBlank { "You stopped this run" })
        is SystemNoticeItem -> Piece.Note(item.id, if (item.level == null || item.level == "info") NoteMark.Info else NoteMark.Warning, RText.withCode(item.message))
        is ErrorItem -> error(item)
        is CompactionItem -> divider(item.id, Dividers.compaction(item, idle(item.runId)))
        is HandoffItem -> Piece.Note(item.id, NoteMark.Handoff, RText.plain("Context handoff"), item.status == ItemStatus.Failed, handoff = Handoffs.of(item, runs()))
        is ForkItem -> note(item.id, NoteMark.Fork, "Thread forked")
        is ThreadCreatedItem -> note(item.id, NoteMark.Thread, "Thread created")
        is NotificationItem -> Piece.Note(item.id, NoteMark.Bell, RText.plain(item.summary), bad = item.outcome == "failed")
        is SecretRequestItem -> note(item.id, NoteMark.Lock, item.label, item.secretStatus)
        is LinkRequestItem -> note(item.id, NoteMark.Link, "Link ${item.label ?: item.url ?: ""}".trim(), item.linkStatus)
        is HandoffRequestItem -> if (item.handoffStatus == "pending") Piece.Hidden else note(item.id, NoteMark.Handoff, "Move this thread", if (item.handoffStatus == "accepted") "to ${item.acceptedLabel ?: "another machine"}" else item.handoffStatus)
        is FeedbackRequestItem -> note(item.id, NoteMark.Mail, "Feedback for the T3 team", item.feedbackStatus)
        else -> Piece.Unsupported(item.id, item.title.orEmpty())
    }

    private fun error(item: ErrorItem): Piece {
        val limit = item.failure.kind == "usage_limit"
        val bad = !limit && item.status == ItemStatus.Failed
        val tried = ProviderRetry.of(item.retry)
        // What is wrong, in red, and below it what the provider said, to be read.
        if (bad) {
            val title = tried?.label(item.status, limit = false) ?: item.title?.trim()?.ifEmpty { null } ?: "Provider error"
            return Piece.Note(item.id, NoteMark.Warning, RText.withCode(item.failure.message.trim()), bad = true, title = title)
        }
        tried?.let { return Piece.Note(item.id, NoteMark.Warning, RText.withCode(it.words(item.status, limit, item.failure.message))) }
        // T3 thread-work-log: a failed limit says when to retry, in the phone's time and zone.
        val retry = if (limit && item.status == ItemStatus.Failed) item.failure.resetAt?.let(::retryAfter) else null
        val words = retry ?: item.failure.message.ifBlank { if (limit) "Usage limit reached" else "Provider error" }
        return Piece.Note(item.id, NoteMark.Warning, RText.withCode(words))
    }

    private fun note(id: String, mark: NoteMark, text: String, more: String? = null) =
        Piece.Note(id, mark, RText.plain(if (more.isNullOrBlank()) text else "$text ${oneLine(more)}"))

    private fun code(id: String, mark: NoteMark, text: String, code: String) =
        Piece.Note(id, mark, RTextBuilder().add("$text ").add(code, Style.CODE).build())
}

/** What became of the command stands at the end of the line, so a long command does not push it out (T3 `commandNotificationLabel`). */
private fun noticeStep(item: NotificationItem): Step {
    val parts = COMMAND_OVER.matchEntire(item.summary)
    return Step(item, StepKind.Notice, oneLine(parts?.groupValues?.get(1) ?: item.summary), StepEnd(parts?.groupValues?.get(2).orEmpty()), emptyList())
}

private val COMMAND_OVER = Regex("""(Command ".+") ((?:finished|failed|was stopped|updated)(?: \(exit -?\d+\))?)""")

/** The source is read only where the outcome says it may matter. */
internal fun isCommandCompletion(item: NotificationItem): Boolean {
    if (item.outcome != "completed") return false
    val source = item.source?.let { raw -> safely { raw.parse() } } as? JsonObject
    return (source?.get("kind") as? JsonPrimitive)?.contentOrNull == "command"
}

/** "Usage limit reached. Retry after Dec 6, 3:00 PM (Europe/Berlin)."; null for a time that cannot be read. */
internal fun retryAfter(iso: String): String? {
    val at = runCatching { java.time.Instant.parse(iso) }.getOrNull() ?: return null
    val zone = java.time.ZoneId.systemDefault()
    val time = java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a", java.util.Locale.getDefault()).format(at.atZone(zone))
    return "Usage limit reached. Retry after $time (${zone.id})."
}

/** Question id to the answer's words. T3 sends a text, a list of texts or an object with one of both. */
internal fun answersIn(tree: JsonElement?): Map<String, String> {
    val answers = ((tree as? JsonObject)?.get("answers") ?: tree) as? JsonObject ?: return emptyMap()
    val out = LinkedHashMap<String, String>()
    for ((id, value) in answers) words(value)?.let { out[id] = it }
    return out
}

/** The questions answered with an empty list: nothing was chosen where that is an answer. */
internal fun emptyIn(tree: JsonElement?): Set<String> {
    val answers = ((tree as? JsonObject)?.get("answers") ?: tree) as? JsonObject ?: return emptySet()
    return answers.filterValues { it is JsonArray && it.isEmpty() }.keys
}

/** Question id to the files given with its answer (`attachmentsByQuestionId`). */
internal fun filesIn(tree: JsonElement?): Map<String, List<AttachmentMark>> {
    val by = (tree as? JsonObject)?.get("attachmentsByQuestionId") as? JsonObject ?: return emptyMap()
    return by.mapNotNull { (id, list) ->
        val names = (list as? JsonArray).orEmpty().mapNotNull { file ->
            fun of(key: String) = ((file as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull?.ifBlank { null }
            of("name")?.let { AttachmentMark(of("id").orEmpty(), it, of("type") == "image" || of("mimeType")?.startsWith("image/") == true) }
        }
        if (names.isEmpty()) null else id to names
    }.toMap()
}

private fun words(value: JsonElement): String? = when (value) {
    is JsonPrimitive -> value.takeIf { it.isString }?.contentOrNull
    is JsonArray -> value.mapNotNull { words(it) }.joinToString(", ")
    is JsonObject -> (value["answers"] ?: value["answer"] ?: value["value"])?.let { words(it) }
}?.takeIf { it.isNotBlank() }

private fun safely(read: () -> JsonElement): JsonElement? = try {
    read()
} catch (_: IllegalArgumentException) {
    null
}

internal fun marksOf(messageId: String, attachments: List<Attachment>): List<AttachmentMark> = attachments.map {
    AttachmentMark(it.id, it.name ?: "File", it.type == "image" || it.mimeType?.startsWith("image/") == true, AttachmentMark.sentName(messageId, it.name.orEmpty(), it.sizeBytes ?: 0))
}

/** Notes of what went on in a run, as T3 folds them: approvals, stops, notices, errors. Notifications, handoffs and requests stay. */
private val FOLDING = setOf(NoteMark.Check, NoteMark.No, NoteMark.Stop, NoteMark.Info, NoteMark.Warning, NoteMark.Question)

/** The message a thread begins with where it was moved to. */
private val MOVED = Regex("thread:import:[0-9a-f]+:continue")
