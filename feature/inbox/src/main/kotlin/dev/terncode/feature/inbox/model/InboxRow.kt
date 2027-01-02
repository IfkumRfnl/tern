package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable
import dev.terncode.design.project.ProjectMark

/** A thread on one machine. [text] is the stable key of its row. */
@Immutable
data class ThreadKey(val environmentId: String, val threadId: String) {
    val text: String = "$environmentId:$threadId"
}

/** The sections, in the order they are shown. */
enum class Bucket { NeedsYou, Working, Recent, Snoozed, Settled }

/** Which provider mark stands at the end of the second line. */
enum class ProviderMark { Claude, Codex, Gemini, Local, Cursor, Xai, OpenCode }

/** [Unknown]: only that there is one, which the machine found by the branch. */
enum class PullState { Open, Draft, Merged, Closed, Unknown }

/** What tells two accounts of one agent apart at its logo (T3 `ProviderInstanceIcon`). [accent]: the account's own colour, ARGB. */
@Immutable
data class ProviderBadge(val initials: String, val accent: Int? = null)

@Immutable
data class RowPull(val number: Int, val state: PullState, val title: String = "")

/**
 * One object per project, shared by its rows. [letter] is its monogram, [avatar] the index of its colour in [dev.terncode.design.project.ProjectColors].
 * [group]: its repository's key, which projects on several machines share (empty when unknown).
 */
@Immutable
data class RowProject(val environmentId: String, val id: String, val name: String, val letter: String, val avatar: Int, val mark: ProjectMark? = null, val group: String = "", val folder: String? = null) {
    /** As it is drawn: with its favicon once the shell has said where that is. */
    val badge: ProjectMark get() = mark ?: ProjectMark(environmentId, "", null, letter, avatar)
}

/**
 * Where the row stands. Higher [sortKey] first inside a bucket. [canSnooze] is false while a subagent asks, a guest waits
 * or a message just sent has not started (T3 `canSnooze`): any of those would wake it at once.
 */
@Immutable
data class RowPlace(
    val bucket: Bucket,
    val sortKey: Long,
    val pinned: Boolean = false,
    val unread: Boolean = false,
    val canSnooze: Boolean = true,
    /** What an undo of Settle or Unpin restores; null for a row from the cache. */
    val memo: PlaceMemo? = null,
)

/** Milliseconds since the epoch; 0 means none. */
@Immutable
data class RowTime(val activityAt: Long, val workingSince: Long = 0, val snoozedUntil: Long = 0)

enum class LineKind {
    /** Plain words. */
    Plain,

    /** A command, drawn in the code font after a `$`. */
    Code,

    /** A question of the agent. */
    Question,

    /** Wants to edit [RowLine.files] files. */
    Edits,

    /** Plain words that report a failure. */
    Failed,
}

/** The second line: what is happening now. */
@Immutable
data class RowLine(
    val kind: LineKind,
    val text: String = "",
    val files: Int = 0,
    val added: Int = 0,
    val removed: Int = 0,
)

enum class RequestKind { Command, Files, Question, Other }

/**
 * What waits for the user. [command] is the whole command when the source knows it; without it the row offers Review,
 * never Allow.
 */
@Immutable
data class RowRequest(val id: String, val kind: RequestKind, val command: String? = null, val answer: RowAnswer = RowAnswer()) {
    /** It asks what [other] asked. */
    fun asksAs(other: RowRequest): Boolean = id == other.id && kind == other.kind && command == other.command
}

/** What became of the user's answer, by the outbox and the connection. */
enum class AnswerPhase {
    Open,

    /** Tapped, or stored and on its way. */
    Going,

    /** The machine has it. */
    Given,

    /** Stored, and the machine is not there. */
    Waiting,

    /** It may have arrived. */
    NotConfirmed,
    NotSent,
    NotDelivered,
    Refused,

    /** The request waits no more. */
    Over,
}

/** [tap] counts the taps of this phone: a row that has heard of a tap speaks for it. */
@Immutable
data class RowAnswer(val phase: AnswerPhase = AnswerPhase.Open, val allow: Boolean = false, val tap: Long = 0) {
    /** There can be no second one now. */
    val stands: Boolean
        get() = when (phase) {
            AnswerPhase.Open, AnswerPhase.NotSent, AnswerPhase.NotDelivered, AnswerPhase.Refused -> false
            else -> true
        }

    /** Empty where there is nothing to say. */
    fun words(machine: String): String = when (phase) {
        AnswerPhase.Open -> ""
        AnswerPhase.Going -> if (allow) "Allowing…" else "Denying…"
        AnswerPhase.Given -> if (allow) "Allowed" else "Denied"
        AnswerPhase.Waiting -> "Waiting for ${machine.ifEmpty { "the machine" }}"
        AnswerPhase.NotConfirmed -> "Not confirmed"
        AnswerPhase.NotSent -> "Not sent"
        AnswerPhase.NotDelivered -> "Not delivered"
        AnswerPhase.Refused -> "Refused"
        AnswerPhase.Over -> "Answered"
    }
}

@Immutable
/** [issue]: the linked issue's key, or how many; [subagents] at work; [queued]: a message of this phone waits to go. */
data class RowMarks(
    val provider: ProviderMark, val pull: RowPull? = null, val branch: String? = null,
    val issue: String? = null, val subagents: Int = 0, val queued: Boolean = false,
    /** For search only: how often it is opened. */
    val opens: RowOpens? = null,
    /** Its thread group (T3's Thread groups beta), whether or not its machine has the beta on. */
    val group: RowGroup? = null,
    /** Which model of which provider instance; empty for a row from the cache. */
    val agent: String = "",
    /** T3 `canMarkThreadUnread`: its last run ended by itself, and was no quiet check of a scheduled task. */
    val canMarkUnread: Boolean = false,
    /** Every pull request of the thread, `host/repository#number`: a group counts each one once. */
    val pulls: List<String> = emptyList(),
    /** Null when its agent's logo says enough. */
    val badge: ProviderBadge? = null,
    /** Set for a T3 captain. */
    val captain: CaptainMark? = null,
)

/** [hasLine]: the line under its title is its own, where its work stands. [working]: how many of its threads work, where the line does not say so. */
@Immutable
data class CaptainMark(val hasLine: Boolean = false, val working: Int = 0)

/**
 * One row of the inbox: only what the list draws and sorts by, no thread content (the narrow columns of PLAN.md 2.14
 * `thread_shell`). A row that did not change keeps its object: the list skips it.
 */
@Immutable
class InboxRow(
    val key: ThreadKey,
    val project: RowProject,
    val title: String,
    val place: RowPlace,
    val time: RowTime,
    val line: RowLine,
    val marks: RowMarks,
    val request: RowRequest? = null,
    /** What it says in place of its time, as T3's list does; null for its time. */
    val status: RowStatus? = null,
    /** Its machine checks in after the app came back, so what it says can be old news (T3 #51161 `staleRowEnvironmentIds`). */
    val syncing: Boolean = false,
) {
    val bucket: Bucket get() = place.bucket
    val working: Boolean get() = place.bucket == Bucket.Working

    /** Unread as drawn: a completion read from rows that are still checking in can be old news, so it is not marked. */
    val unreadShown: Boolean get() = place.unread && !syncing

    /** Drawn at 0.76: a ready row whose machine checks in. Busy rows and rows that ask for something stay clear (T3 `syncDimmed`). */
    val syncDimmed: Boolean get() = syncing && (status == null || status.kind == RowStatusKind.Woke) && !marks.queued

    /** What stands in place of the time: its status, or Done for a finished run the user has not seen (T3 `threadRowStatusLabel`). */
    val shown: RowStatus? get() = status ?: if (unreadShown && bucket != Bucket.Snoozed) DONE else null

    /** Its agent works now: the tern flies for it. T3 fades such a row to 55%; here what is alive looks alive. */
    val atWork: Boolean get() = busy && status?.kind != RowStatusKind.Waiting

    /** At work, or waiting for what it started. */
    val busy: Boolean get() = when (status?.kind) {
        null -> working
        RowStatusKind.Working, RowStatusKind.Goal, RowStatusKind.SettingUp, RowStatusKind.Waiting -> true
        else -> false
    }

    /** Waiting, or read with nothing new: its title is not set in medium (T3 `shouldRecedeThreadListRow`, without the rows at work). A captain stays clear. */
    val recedes: Boolean get() = marks.captain == null && !atWork && (busy || (status == null || status.kind == RowStatusKind.Approval) && !place.unread)

    /** Read with nothing new: its title is muted too. */
    val titleMuted: Boolean get() = status == null && recedes && !busy && !syncing && !marks.queued

    fun with(place: RowPlace = this.place, time: RowTime = this.time, line: RowLine = this.line): InboxRow =
        InboxRow(key, project, title, place, time, line, marks, request, status, syncing)

    fun withTitle(title: String): InboxRow = InboxRow(key, project, title, place, time, line, marks, request, status, syncing)

    fun withRequest(request: RowRequest?): InboxRow = InboxRow(key, project, title, place, time, line, marks, request, status, syncing)

    fun withMarks(marks: RowMarks): InboxRow = InboxRow(key, project, title, place, time, line, marks, request, status, syncing)

    fun withStatus(status: RowStatus?): InboxRow = InboxRow(key, project, title, place, time, line, marks, request, status, syncing)

    fun withSyncing(on: Boolean): InboxRow = if (on == syncing) this else InboxRow(key, project, title, place, time, line, marks, request, status, on)

    override fun equals(other: Any?): Boolean = this === other || other is InboxRow && sameHead(other) && sameTail(other)

    private fun sameHead(o: InboxRow) = key == o.key && title == o.title && place == o.place && time == o.time && status == o.status && syncing == o.syncing

    private fun sameTail(o: InboxRow) = line == o.line && request == o.request && project == o.project && marks == o.marks

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = "InboxRow(${key.text}, ${place.bucket}, $title)"
}

private val DONE = RowStatus(RowStatusKind.Done)

/** [next] with the object of [previous] for every row whose content is the same. */
fun keepIdentity(previous: Map<ThreadKey, InboxRow>, next: List<InboxRow>): List<InboxRow> =
    next.map { row -> previous[row.key]?.takeIf { it == row } ?: row }
