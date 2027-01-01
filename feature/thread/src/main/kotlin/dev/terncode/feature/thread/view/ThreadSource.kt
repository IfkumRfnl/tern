package dev.terncode.feature.thread.view

import androidx.compose.runtime.Immutable
import dev.terncode.feature.thread.model.GoalOrder
import dev.terncode.feature.thread.model.Handoff
import dev.terncode.feature.thread.model.ThreadBars
import dev.terncode.feature.thread.model.WorkflowGroup
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** Where one open thread comes from and where its actions go. */
interface ThreadSource {
    /** What stands around the timeline; a value in it changes only when it is drawn differently. */
    val frame: StateFlow<ThreadFrame>

    /** The messages that this phone sent and that the thread may not have yet, oldest first. */
    val outgoing: StateFlow<List<Outgoing>>

    val pictures: Pictures? get() = null

    /** The icons of tools; null where there are none to be had. */
    val toolIcons: ToolPictures? get() = null

    /** The picture that `![](href)` in a message shows, loaded through [pictures]; null where none is loaded ([PictureMarks.ofMarkdown]). */
    fun pictureOf(href: String): AttachmentMark? = null

    /** What the thread [threadId] is called, on the machine [environmentId] or on this thread's own; null while that is not known here. */
    fun titleOf(threadId: String, environmentId: String?): String? = null

    /** [titleOf], now and whenever it is another one. */
    fun titles(threadId: String, environmentId: String?): Flow<String?> = emptyFlow()

    /** The tail of the last visit. Any thread but the main one. */
    val tails: TailStore

    /** Whether what is known here is all there is, or as good as it gets for now. False: the thread has moved on, and its latest is on its way. Any thread. */
    val isLatest: Boolean get() = true

    /** The watcher is told until the returned handle is closed. Any thread. */
    fun watch(watcher: ThreadWatcher): AutoCloseable

    /** Main thread, returns at once. */
    fun dispatch(action: ThreadAction)

    /** What is behind a step, now and as it grows, until the handle is closed. [tell] is called on any thread. */
    fun detail(itemId: String, tell: (StepContent) -> Unit): AutoCloseable
}

/** Top bar, workspace chip and sheet. */
@Immutable
data class ThreadFrame(
    val title: String,
    val project: String,
    val machine: MachineMark,
    val workspace: Workspace = Workspace(),
    val pinned: Boolean = false,
    /** The app is behind the machine: the hairline runs. Not while [linkNote] says that it is out of reach: a line that runs asks for every frame. */
    val behind: Boolean = false,
    val dock: DockMarks = DockMarks(),
    /** Above the run strip: a child that asks, the goal, the turn's agents. */
    val bars: ThreadBars = ThreadBars(),
    /** The connection retries on its own (T3 `connectionRetryLabel`): "Reconnecting…", after the machine's name. */
    val linkNote: String? = null,
    /** "Subagent of {title}" or "From {origin}" in the place of the project (T3 ThreadRouteScreen's subtitle). */
    val origin: String? = null,
    /** Why nothing of the thread can come yet; shown while there are no rows. */
    val unopened: Unopened? = null,
    /** The side chats beside it, newest first (T3 ThreadSideChatsRow). */
    val sideChats: List<SideChatMark> = emptyList(),
    /** "Guest link active", "{name} is a guest", "Guest link expired" while a guest link is there (T3 ThreadGuestShareBar). */
    val guest: String? = null,
    /** What the model picked in the composer would hand the thread's context to. */
    val handoff: Handoff? = null,
    /** The workflow whose script opened this thread, as the thread that started it knows it. */
    val workflow: WorkflowGroup? = null,
)

/** [needs]: "approval" or "input" while it asks something. */
@Immutable
data class SideChatMark(val id: String, val title: String, val needs: String? = null)

/** T3 ThreadRouteScreen's `ThreadUnavailableScreen` and `ThreadConnectionWaitScreen`, for the thread's [machine]. */
@Immutable
data class Unopened(val kind: UnopenedKind, val machine: String)

enum class UnopenedKind { NoMachine, Unsupported, SwitchedOff, Connecting, Unreachable }

/** What became of the user's orders: a Stop, and by message what is being done with one that waits. Where there is an entry there is no button. */
@Immutable
/** [stopAsks]: the thread's title while Stop of the active run is still to be confirmed; null once confirmed, and Stop then goes at once. */
data class DockMarks(
    val stop: StopMark? = null,
    val queue: Map<String, String> = emptyMap(),
    val canSend: Boolean = false,
    /** Waiting messages that need their own turn: no Send now for them while a run is on. */
    val ownTurn: Set<String> = emptySet(),
    val resume: ResumeMark? = null,
    val stopAsks: String? = null,
)

/**
 * The thread can go on: [words] say why it does not, [button] has it do so. [isQueue]: only messages wait, no run was
 * stopped. [limited]: the run that a usage limit ended; its card above the composer says so, and what else of the thread says it again is left out (T3 `withoutUsageLimitNoticeRows`).
 */
@Immutable
data class ResumeMark(val words: String, val button: String, val busy: Boolean, val limited: String? = null, val isQueue: Boolean = false)

/** Said in the place of "Stop". */
@Immutable
data class StopMark(val text: String)

/** [tint] picks the dot's colour as in the inbox. */
@Immutable
data class MachineMark(val name: String, val tint: Int, val online: Boolean)

@Immutable
data class Workspace(
    val branch: String = "",
    val added: Int = 0,
    val removed: Int = 0,
    val files: Int = 0,
    val tools: WorkspaceTools = WorkspaceTools(),
    /** Finished turns whose changes can be asked for, and how many files the last of them touched. The whole is known only when it is asked for. */
    val turns: Int = 0,
    val lastFiles: Int = 0,
    /** The thread's pull requests, open ones first (T3 4d7a7c2ad): the first few are rows of the branch menu. */
    val linked: List<LinkedPull> = emptyList(),
) {
    val hasChanges: Boolean get() = added + removed > 0
}

/** What the row of the changes says under its name. */
fun Workspace.changesWords(): String = when {
    hasChanges -> "${filesWords(files)}, not committed"
    // The folder and its branch can hold changes that no turn made.
    turns == 0 -> "Uncommitted work and the branch"
    lastFiles == 0 -> "See what this thread changed"
    else -> "Last turn: ${filesWords(lastFiles)}"
}

private fun filesWords(n: Int) = if (n == 1) "1 file" else "$n files"

/** The live part of each row. Empty shows nothing. */
@Immutable
data class WorkspaceTools(
    val terminal: String = "",
    val browser: String = "",
    val git: String = "",
    val pull: PullMark? = null,
    val agents: Int = 0,
    val background: Int = 0,
    val sideChats: Int = 0,
)

enum class PullPhase { Open, Merged, Closed, Draft }

@Immutable
data class PullMark(val number: Int, val phase: PullPhase)

/** A row of the branch menu: `PR #12`, `Open · Its title`. [phase] is null until the host has read it. */
@Immutable
data class LinkedPull(val url: String, val title: String, val subtitle: String, val phase: PullPhase?) {
    val open: Boolean get() = phase == null || phase == PullPhase.Open || phase == PullPhase.Draft
}

enum class WorkspaceTool { Changes, Files, Terminal, Browser, Devices, Git, PullRequest, Agents, Background, SideChats }

/** A message this phone sent. [id] is the message id, the same one the thread will have. */
@Immutable
data class Outgoing(
    val id: String,
    val text: String,
    val attachments: List<AttachmentMark> = emptyList(),
    val line: SendLine? = null,
    /** Its files are still on their way to the machine: nobody works on it yet. */
    val isUploading: Boolean = false,
    /** It waits for the run to end: it goes to the others that do, above the composer. */
    val queues: Boolean = false,
)

/** The line under the bubble, in the words of the composer's rules. */
@Immutable
data class SendLine(
    val text: String,
    val tone: SendTone = SendTone.Quiet,
    val mark: SendMark? = null,
    val retry: String? = null,
    val edit: Boolean = false,
    /** What the user has to agree to before the message is dropped; null: it cannot be dropped. */
    val discard: String? = null,
)

enum class SendTone { Quiet, Warning, Bad }

enum class SendMark { Sent, Retrying, Failed }

/** [sent]: what a file of a message is called on the phone that sent it ([sentName]); the machine gives it an [id] of its own once it has the message. */
@Immutable
data class AttachmentMark(val id: String, val name: String, val image: Boolean, val sent: String? = null) {
    companion object {
        /** The same on both sides: T3 leaves name and size as they were (`claimPendingAttachments`, server AttachmentClaims.ts at bd8b92385). */
        fun sentName(messageId: String, name: String, size: Long): String = "$messageId/$size/$name"
    }
}

/** A message that waits for the run to end. */
@Immutable
/** [whole]: all of its words, for an edit; [text] is the chip's one line; [files]: what goes with it. */
data class Queued(val id: String, val text: String, val whole: String = text, val files: List<AttachmentMark> = emptyList())

sealed interface ThreadAction {
    data object LoadEarlier : ThreadAction

    /** Earlier history until the message [messageId] is there: a jump from message search. */
    data class LoadThrough(val messageId: String) : ThreadAction

    /** The work behind a collapsed row; [done] hears false when it could not come, on any thread. */
    class LoadWork(val itemId: String, val done: (Boolean) -> Unit = {}) : ThreadAction {
        override fun equals(other: Any?) = other is LoadWork && other.itemId == itemId
        override fun hashCode() = itemId.hashCode()
        override fun toString() = "LoadWork($itemId)"
    }

    data object Stop : ThreadAction
    data class EditQueued(val message: Queued) : ThreadAction

    /** The reply goes with the next message, as T3's quote of a response does: the agent reads it again by its id. */
    data class Quote(val messageId: String) : ThreadAction

    /** New words for a queued message, which keeps its place (T3: `queued-run.edit`). */
    /** [kept]: the ids of its files that stay, when the user removed one; null leaves them as they are. */
    data class ReviseQueued(val message: Queued, val text: String, val kept: List<String>? = null) : ThreadAction
    data class RemoveQueued(val message: Queued) : ThreadAction

    /** Now, not when the run is done. */
    data class SendQueued(val message: Queued) : ThreadAction

    /** One place up or down among the messages that wait (T3: `queued-run.reorder`). */
    data class MoveQueued(val message: Queued, val up: Boolean) : ThreadAction
    data object Resume : ThreadAction

    /** `/goal resume` or `/goal clear`, sent as a message of its own; the draft stays. */
    data class Goal(val order: GoalOrder) : ThreadAction

    /** One of the turn's agents, by the id of its record. */
    data class StopAgent(val agentId: String) : ThreadAction
    data class RetrySend(val messageId: String) : ThreadAction
    data class TakeBack(val messageId: String) : ThreadAction

    /** The user has agreed to [SendLine.discard]. */
    data class Discard(val messageId: String) : ThreadAction
    data class Fork(val messageId: String) : ThreadAction
    data class RollBack(val messageId: String, val files: Boolean) : ThreadAction
    data class Pin(val on: Boolean) : ThreadAction
    data object Snooze : ThreadAction
    data object Settle : ThreadAction
    data object Archive : ThreadAction

    /** Try the thread's machine now (T3's tap on the connection status). */
    data object Reconnect : ThreadAction

    /** Switch the thread's machine on again. */
    data object TurnOn : ThreadAction
}

/** What an opened step shows. */
@Immutable
sealed interface StepContent {
    data object Waiting : StepContent

    /** [pictures]: those a tool answered with, shown above its words. [log]: the file with all of it, where this is only its beginning; empty when that is kept nowhere. */
    data class Output(val text: String, val pictures: List<AttachmentMark> = emptyList(), val log: String? = null) : StepContent

    data class Patch(val diff: String) : StepContent

    /** [code] is set in the code font between the two texts. */
    data class Words(val text: String, val code: String = "", val after: String = "") : StepContent

    data class Failed(val message: String) : StepContent
}

/** Kept tails, one per thread. The format of the payload is [dev.terncode.feature.thread.model.TailCodec]'s. */
interface TailStore {
    fun read(): StoredTail?

    /** Replaces the one there is. */
    fun write(tail: StoredTail)
}

/** A row of `thread_tail`; [codecVersion] is its `render_version`. */
class StoredTail(val sequence: Long, val codecVersion: Int, val payload: ByteArray, val scrollAnchor: String?)
