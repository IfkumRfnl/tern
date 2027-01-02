// What a shell row says is ported from T3 Code packages/client-runtime/src/state/models.ts (shellRuntime, presentThreadShell)
// and apps/mobile/src/features/threads/threadListV2.ts (threadHasUnseenCompletion) at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.inbox.sync

import dev.terncode.design.icons.Brands
import dev.terncode.design.project.ProjectMark
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.CaptainMark
import dev.terncode.feature.inbox.model.GroupIcon
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.PendingFacts
import dev.terncode.feature.inbox.model.PlaceMemo
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowAnswer
import dev.terncode.feature.inbox.model.RowGroup
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.RunFacts
import dev.terncode.feature.inbox.model.ShelfFacts
import dev.terncode.feature.inbox.model.ThreadFacts
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.bucketOf
import dev.terncode.feature.inbox.model.sortKey
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.ShellProject
import dev.terncode.protocol.model.ShellThread
import dev.terncode.sync.ServerClock
import java.time.DateTimeException
import java.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The text of a request, which the shell row does not have (decision 007). */
class RequestText(val requestId: String, val kind: RequestKind, val text: String = "", val files: Int = 0, val added: Int = 0, val removed: Int = 0)

/** What became of the answer to one request. */
class RequestAnswered(val requestId: String, val answer: RowAnswer) {
    override fun equals(other: Any?) = other is RequestAnswered && requestId == other.requestId && answer == other.answer

    override fun hashCode() = requestId.hashCode()
}

/** What a row shows besides its shell row. [trouble]: a message that waits for the user, in a few words. */
class RowExtras(
    val request: RequestText? = null,
    val childAsks: ChildAsks = ChildAsks.Nothing,
    val trouble: String? = null,
    val answer: RequestAnswered? = null,
    val link: RowLink = RowLink.CONNECTED,
    /** A message of this phone waits to go to it. */
    val queued: Boolean = false,
    /** Of a captain: what its threads do and need. */
    val captain: CaptainWork? = null,
) {
    companion object {
        val NONE = RowExtras()
    }
}

/** Whether a subagent of the thread waits for the user. */
enum class ChildAsks { Nothing, Approval, Question }

/** Shell rows as rows of the inbox. Pure; any thread. */
object ShellRows {
    /** Threads of subagents, side chats and workflow steps are shown inside others. */
    fun isListed(t: ShellThread): Boolean = t.archivedAt == null && t.deletedAt == null &&
        t.lineage.let { it == null || it.relationshipToParent != SUBAGENT && !it.sideChat && !it.workflowStep }

    /** The thread [t] was delegated from, by T3's `delegatedFrom`. */
    fun delegatedFrom(t: ShellThread): ThreadKey? = keyIn(runCatching { t.delegatedFrom?.parse() as? JsonObject }.getOrNull())

    /** The copy [t] left on another machine when it moved here. That machine may be off and not know of the move (T3 bcd6211d5d). */
    fun movedFrom(t: ShellThread): ThreadKey? = keyIn(runCatching { t.movedFrom?.parse() as? JsonObject }.getOrNull())

    private fun keyIn(o: JsonObject?): ThreadKey? {
        fun of(name: String) = (o?.get(name) as? JsonPrimitive)?.contentOrNull
        return ThreadKey(of("environmentId") ?: return null, of("threadId") ?: return null)
    }

    /** Where [t] goes on, when it has moved to another machine. */
    fun movedTo(t: ShellThread): ThreadKey? {
        val h = runCatching { t.handoff?.parse() as? JsonObject }.getOrNull() ?: return null
        fun of(name: String) = (h[name] as? JsonPrimitive)?.contentOrNull
        return if (of("state") == "departed") ThreadKey(of("environmentId") ?: return null, of("threadId") ?: return null) else null
    }

    /** What [t] asks the user, when it is a subagent's thread. */
    fun asks(t: ShellThread): ChildAsks = when {
        t.lineage?.relationshipToParent != SUBAGENT || t.deletedAt != null -> ChildAsks.Nothing
        isApproval(t) -> ChildAsks.Approval
        t.pendingRuntimeRequest?.kind == USER_INPUT -> ChildAsks.Question
        // A wait only the user can end outlives the child's run and rolls up as a question (T3 threadShell.ts `waitsOnUser`).
        BackgroundTasks.needsUser(t.pendingBackgroundTasks) -> ChildAsks.Question
        else -> ChildAsks.Nothing
    }

    fun project(environmentId: String, p: ShellProject): RowProject {
        val name = p.title.ifBlank { p.workspaceRoot.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') }
        val mark = ProjectMark.of(environmentId, name, p.workspaceRoot, p.faviconPath, iconOf(p))
        val identity = runCatching { p.repositoryIdentity?.parse() }.getOrNull()
        val group = dev.terncode.feature.inbox.model.ListFilters.repositoryKey(identity)
        val folder = dev.terncode.feature.inbox.model.ListFilters.repositoryFolder(identity, p.workspaceRoot)
        return RowProject(environmentId, p.id, name, mark.text, mark.color, mark, group.orEmpty(), folder)
    }

    /** The project's own choice of icon, as T3 keeps it: `kind` and its strings. */
    private fun iconOf(p: ShellProject): Map<String, String>? {
        val o = runCatching { p.projectIcon?.parse() }.getOrNull() as? JsonObject ?: return null
        return o.mapNotNull { (k, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.let { k to it.content } }.toMap()
    }

    /** [remoteWorking]: T3's `remoteWorking`, a task it delegated works elsewhere; it puts the thread among the working. */
    fun facts(t: ShellThread, child: ChildAsks = ChildAsks.Nothing, remoteWorking: Boolean = false, queued: Boolean = false): ThreadFacts {
        val status = statusOf(t)
        val asked = t.pendingRuntimeRequest?.kind == USER_INPUT
        // A wait only the user can finish asks too; the newest of it and an open question wakes a snooze (T3 `pendingUserInputAt`).
        val waits = BackgroundTasks.needsUser(t.pendingBackgroundTasks)
        val isQuestion = asked || waits
        val questionAt = maxOf(if (asked) millis(t.pendingRuntimeRequest?.createdAt) else 0, if (waits) BackgroundTasks.needsUserAt(t.pendingBackgroundTasks) else 0)
        return ThreadFacts(
            PendingFacts(
                approval = isApproval(t) || child == ChildAsks.Approval,
                question = isQuestion || child == ChildAsks.Question,
                questionAt = if (isQuestion) questionAt else 0,
                guests = t.pendingGuestMessageCount ?: 0,
            ),
            runOf(t, status, remoteWorking),
            // A settled thread with a message waiting to go stays out of Settled (T3 threadList.ts `queuedThreadKeys`).
            ShelfFacts(t.settledOverride == "settled" && !queued, millis(t.snoozedAt), millis(t.snoozedUntil)),
            gone = t.archivedAt != null || t.deletedAt != null,
            lastVisitedAt = millis(t.lastVisitedAt),
            isCaptain = t.captain != null,
        )
    }

    private fun runOf(t: ShellThread, status: RunStatus?, remoteWorking: Boolean): RunFacts {
        val failed = status == RunStatus.Failed
        val limited = failed && t.lastErrorClass == "usage_limit"
        val failedAt = if (t.status == RunStatus.Failed) firstOf(t.latestRunCompletedAt, t.latestRunStartedAt, t.latestRunRequestedAt) else millis(t.updatedAt)
        return RunFacts(status in ACTIVE || remoteWorking, failed && !limited, limited, if (failed) failedAt else 0)
    }

    internal fun asksApproval(t: ShellThread) = isApproval(t)

    internal fun wasStopped(t: ShellThread) = t.status == RunStatus.Interrupted || t.status == RunStatus.Cancelled

    private fun isApproval(t: ShellThread) = t.pendingRuntimeRequest.let { it != null && it.kind != USER_INPUT && it.kind != "auth_refresh" }

    /** Null before the first run. Work the agent waits for keeps a thread going after its run. */
    fun statusOf(t: ShellThread): RunStatus? {
        val parked = t.status != RunStatus.Failed && BackgroundTasks.hold(t.pendingBackgroundTasks)
        if (t.latestRunId == null && !parked) return null
        if (parked) return RunStatus.Idle
        return t.activityRunStatus?.let { RunStatus.Codec.of(it) } ?: t.status
    }

    private fun isUnread(t: ShellThread): Boolean {
        if (t.status == RunStatus.Interrupted || t.status == RunStatus.Cancelled || t.latestRunQuiet) return false
        val visited = millis(t.lastVisitedAt)
        return visited > 0 && millis(completedAt(t)) > visited
    }

    /** T3 `canMarkThreadUnread`: its last run ended by itself with something to say, and none is at work. */
    private fun canMarkUnread(t: ShellThread, facts: ThreadFacts) = !facts.run.active && !t.latestRunQuiet &&
        t.status != RunStatus.Interrupted && t.status != RunStatus.Cancelled && completedAt(t) != null

    /** T3 `presentThreadShell`: on a server without `latestRunCompletedAt`, an idle or ended run finished at `updatedAt`. */
    internal fun completedAt(t: ShellThread): String? = when {
        t.latestRunCompletedSent || t.latestRunCompletedAt != null || t.latestRunId == null -> t.latestRunCompletedAt
        t.status == RunStatus.Idle || t.status in ENDED -> t.updatedAt
        else -> null
    }

    private val ENDED = setOf(RunStatus.Completed, RunStatus.Interrupted, RunStatus.Failed, RunStatus.Cancelled, RunStatus.RolledBack)

    /** Null for a thread that is not listed. */
    fun row(environmentId: String, t: ShellThread, project: RowProject, now: Long, extras: RowExtras = RowExtras.NONE, driver: (String) -> String? = { null }): InboxRow? {
        if (!isListed(t)) return null
        // What its threads need outranks a captain's own work.
        val childAsks = extras.captain?.asks?.takeIf { it != ChildAsks.Nothing } ?: extras.childAsks
        val facts = facts(t, childAsks, extras.link.remoteWorking, extras.queued)
        val bucket = bucketOf(facts, now) ?: return null
        val time = timeOf(t, bucket, facts, environmentId)
        val holds = childAsks != ChildAsks.Nothing || facts.pending.guests > 0 || Snoozing.hasQueuedTurnStart(t, now)
        val place = RowPlace(bucket, if (t.captain != null && bucket == Bucket.Recent) anchorOf(t) else sortKey(bucket, time, millis(t.settledAt)), t.pinnedAt != null, isUnread(t), canSnooze = !holds, memo = PlaceMemo(t.pinnedAt, t.pinOrderKey, t.activeOrderKey, t.unsettledAt, t.snoozedUntil))
        val request = requestOf(t, extras.request, extras.answer)
        val marks = RowMarks(
            provider(driver(t.providerInstanceId) ?: t.providerInstanceId, t.modelSelection.model), PullRows.of(t), t.branch,
            // A captain's own line counts its threads.
            IssueRows.of(t.issues), if (t.captain != null) 0 else t.runningSubagentCount ?: BackgroundTasks.subagents(t.pendingBackgroundTasks), extras.queued, opensOf(t.opens),
            groupOf(t),
            "${t.providerInstanceId}/${t.modelSelection.model}",
            canMarkUnread(t, facts),
            PullRows.keys(t),
            captain = if (t.captain == null) null else captainMark(t, extras.captain),
        )
        val status = RowStatuses.of(t, facts, extras.link, childAsks, extras.captain?.since) ?: Snoozing.wokeAt(t, now)?.let { RowStatus(RowStatusKind.Woke, it) }
        return InboxRow(ThreadKey(environmentId, t.id), project, t.title, place, time, lineOf(t, bucket, extras, placeOf(t, project)), marks, request, status)
    }

    fun groupOf(t: ShellThread): RowGroup? = t.group?.let { RowGroup(it.id, it.name, GroupIcon.of(runCatching { it.icon?.parse() }.getOrNull())) }

    private fun timeOf(t: ShellThread, bucket: Bucket, facts: ThreadFacts, environmentId: String): RowTime {
        val asked = if (bucket == Bucket.NeedsYou) millis(t.pendingRuntimeRequest?.createdAt) else 0
        val activity = maxOf(millis(t.latestRunCompletedAt), millis(t.latestUserMessageAt), millis(t.createdAt), asked)
        // Counted live on the phone's clock: the machine's start, moved by how far its clock is ahead (T3 `toServerClock`).
        val since = if (bucket == Bucket.Working) ServerClock.toPhone(environmentId, firstOf(t.activityRunStartedAt, t.latestRunStartedAt, t.latestRunRequestedAt)) else 0
        return RowTime(activity, if (bucket == Bucket.Working && since == 0L) activity else since, if (bucket == Bucket.Snoozed) facts.shelf.snoozedUntil else 0)
    }

    private fun requestOf(t: ShellThread, text: RequestText?, answered: RequestAnswered?): RowRequest? {
        val pending = t.pendingRuntimeRequest ?: return null
        val kind = kindOf(pending.kind) ?: return null
        val known = text?.takeIf { it.requestId == pending.id && it.kind == kind }
        val answer = answered?.takeIf { it.requestId == pending.id }?.answer ?: RowAnswer()
        return RowRequest(pending.id, kind, if (kind == RequestKind.Command) known?.text?.ifEmpty { null } else null, answer)
    }

    /** T3's kinds of requests. Null for one the user is not asked about. */
    fun kindOf(wire: String): RequestKind? = when (wire) {
        "command" -> RequestKind.Command
        "file-change", "file_change" -> RequestKind.Files
        USER_INPUT -> RequestKind.Question
        "auth_refresh", "dynamic_tool_call" -> null
        else -> RequestKind.Other
    }

    /** T3 sends nothing of what was said last: where a thread is says more than that it is done. */
    private fun placeOf(t: ShellThread, project: RowProject) = listOf(project.name, t.branch.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · ")

    private fun lineOf(t: ShellThread, bucket: Bucket, extras: RowExtras, place: String): RowLine = when {
        extras.trouble != null -> RowLine(LineKind.Failed, extras.trouble)
        captainMark(t, extras.captain).hasLine -> RowLine(LineKind.Plain, captainWords(t).ifEmpty { extras.captain?.counts?.words.orEmpty() })
        t.pendingRuntimeRequest != null && kindOf(t.pendingRuntimeRequest!!.kind) != null -> asked(t, extras.request)
        extras.childAsks != ChildAsks.Nothing -> RowLine(LineKind.Plain, "A subagent needs you")
        (t.pendingGuestMessageCount ?: 0) > 0 -> RowLine(LineKind.Plain, "A guest has written")
        bucket == Bucket.Working -> RowLine(LineKind.Plain, working(t).ifEmpty { place })
        else -> ended(t, place)
    }

    private fun captainWords(t: ShellThread) = oneLine(t.captain?.status.orEmpty())

    /** T3 `captainRowLine`: its own words on where the work stands come first, with a number beside them; then what its threads do. */
    private fun captainMark(t: ShellThread, work: CaptainWork?): CaptainMark = when {
        captainWords(t).isNotEmpty() -> CaptainMark(true, work?.counts?.working ?: 0)
        else -> CaptainMark(!work?.counts?.words.isNullOrEmpty())
    }

    /** T3 `activeThreadAnchor`: what a captain's turns do never moves its row. */
    private fun anchorOf(t: ShellThread) = maxOf(millis(t.createdAt), millis(t.unsettledAt))

    private fun asked(t: ShellThread, text: RequestText?): RowLine {
        val pending = checkNotNull(t.pendingRuntimeRequest)
        val kind = checkNotNull(kindOf(pending.kind))
        val known = text?.takeIf { it.requestId == pending.id && it.kind == kind }
        return when (kind) {
            RequestKind.Command -> if (known == null || known.text.isEmpty()) RowLine(LineKind.Plain, "Wants to run a command") else RowLine(LineKind.Code, known.text)
            RequestKind.Files -> if (known == null || known.files == 0) RowLine(LineKind.Plain, "Wants to change files") else RowLine(LineKind.Edits, "", known.files, known.added, known.removed)
            RequestKind.Question -> RowLine(LineKind.Question, known?.text?.ifEmpty { null } ?: "Has a question")
            RequestKind.Other -> RowLine(LineKind.Plain, known?.text?.ifEmpty { null } ?: "Asks for permission")
        }
    }

    private fun working(t: ShellThread): String = when {
        t.blockedOnThreadWait -> "Waits for another thread"
        statusOf(t) == RunStatus.Queued -> "Queued"
        statusOf(t) == RunStatus.Idle -> "Waits for background work"
        // The step is only known while the thread is open (decision 007).
        else -> ""
    }

    private fun ended(t: ShellThread, place: String): RowLine = when (statusOf(t)) {
        RunStatus.Failed -> RowLine(LineKind.Failed, if (t.lastErrorClass == "usage_limit") "Usage limit reached" else oneLine(t.lastError ?: "Failed"))
        RunStatus.Interrupted, RunStatus.Cancelled -> RowLine(LineKind.Plain, if (place.isEmpty()) "Stopped" else "Stopped · $place")
        else -> RowLine(LineKind.Plain, place)
    }

    private fun oneLine(text: String) = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.take(MOST_TEXT).orEmpty()

    fun provider(driver: String, model: String = ""): ProviderMark = when (Brands.of(driver, model)) {
        Brands.Claude -> ProviderMark.Claude
        Brands.OpenAi -> ProviderMark.Codex
        Brands.Antigravity -> ProviderMark.Gemini
        Brands.Cursor -> ProviderMark.Cursor
        Brands.Xai -> ProviderMark.Xai
        Brands.OpenCode -> ProviderMark.OpenCode
        else -> ProviderMark.Local
    }

    private fun firstOf(vararg times: String?): Long = times.firstNotNullOfOrNull { millis(it).takeIf { ms -> ms > 0 } } ?: 0

    /** 0 for none and for what is no time. */
    fun millis(text: String?): Long = if (text.isNullOrEmpty()) 0 else try {
        Instant.parse(text).toEpochMilli()
    } catch (_: DateTimeException) {
        0
    }

    private const val SUBAGENT = "subagent"
    private const val USER_INPUT = "user_input"
    private const val MOST_TEXT = 200
    private val ACTIVE = setOf(RunStatus.Preparing, RunStatus.Queued, RunStatus.Starting, RunStatus.Running, RunStatus.Waiting, RunStatus.Idle)
}
