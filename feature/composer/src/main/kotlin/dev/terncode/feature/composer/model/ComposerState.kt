package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable
import dev.terncode.feature.composer.search.Suggestion
import kotlinx.coroutines.flow.StateFlow

/**
 * Everything the composer, the run settings and the request card of one thread show, and what they ask for. The wiring
 * to the sync core comes in a later task.
 */
interface ComposerSource {
    val state: StateFlow<ComposerState>

    /**
     * Main thread, returns at once, never throws. The change is in [state] when it returns: what the user chose shows in
     * the next frame, and is taken back if the machine refuses it.
     */
    fun dispatch(action: ComposerAction)
}

/** [id] names the thread, or the draft of a new one ([isNew]). Unchanged parts keep their identity. */
@Immutable
data class ComposerState(
    val id: String,
    val isNew: Boolean = false,
    val run: RunSettings,
    /** For new threads. Chips show only what differs from it. */
    val defaults: RunSettings = run,
    val models: Models = Models(),
    val activity: RunActivity = RunActivity(),
    val suggest: Suggestions = Suggestions(),
    val thread: ThreadSide = ThreadSide(),
) {
    val request: PendingRequest? get() = thread.request
    val outgoing: List<OutgoingMessage> get() = thread.outgoing
}

/** The part that belongs to the thread and not to the run settings. [draft] is what was left in the composer. */
@Immutable
data class ThreadSide(
    val request: PendingRequest? = null,
    val outgoing: List<OutgoingMessage> = emptyList(),
    val draft: Draft = Draft(),
    val attachments: List<Attachment> = emptyList(),
    /** For the line "in harbor-api on Studio". */
    val machine: String = "",
    /** The thread's own word. Nothing here changes it: a message never takes a thread out of it (decision 010). */
    val interactionMode: String = DEFAULT_INTERACTION_MODE,
    val reach: ThreadReach = ThreadReach(),
    val given: GivenBack? = null,
    /** The thread's prompt cache has gone: the next send compacts its history first, unless the user keeps it. */
    val compact: CompactOffer? = null,
    /** What goes with the next message beside its words: a reply quoted, output of a terminal. */
    val context: List<ContextChip> = emptyList(),
    /** A provider's own subagent: a read-only bar stands in the composer's place. */
    val subagent: SubagentBar? = null,
    /** `/clear` is armed: the next message starts a fresh session (T3 FreshSessionNotice). */
    val fresh: Boolean = false,
    /** `/captain` is armed: the new thread starts as a captain (T3 CaptainDraftNotice). */
    val captain: Boolean = false,
    /** What the user may want to ask next, as the machine guesses it: the empty field shows it (T3 `promptSuggestion`). */
    val suggestion: String? = null,
    /** Null where a secret cannot be kept out of the chat. */
    val secrets: SecretRoom? = null,
    /** Requests that closed without an answer: stopped, expired or dismissed. What was typed for them comes back. */
    val unanswered: Set<String> = emptySet(),
    /** What was put in for questions and has not been sent, by request and question: also of requests that closed while nobody looked. */
    val answers: Map<String, Map<String, KeptAnswer>> = emptyMap(),
    /** The files added to the queued message being edited ([ComposerAction.EditQueued]). */
    val editFiles: List<Attachment> = emptyList(),
    /** How often the draft was thrown away from outside: an open field empties itself when this changes. */
    val discards: Int = 0,
)

/** Where a secret of a message is kept: the machine's own files, or read once from [sources] such as 1Password. */
@Immutable
data class SecretRoom(val sources: List<SecretFrom> = emptyList())

@Immutable
data class SecretFrom(val id: String, val label: String, val example: String)

/** A secret on its way to the machine: [value], or [reference] in the source [from]. Never saved, never logged. */
class SecretGiven(val value: String = "", val from: String? = null, val reference: String = "") {
    override fun toString() = "SecretGiven"
}

/** The machine's file that holds it, or why there is none. */
class SecretKept(val file: String?, val trouble: String = "")

@Immutable
data class ContextChip(val id: String, val label: String)

/** [tokens] of history; [keepsAll]: the user chose to send with all of it. */
@Immutable
data class CompactOffer(val tokens: Long, val keepsAll: Boolean)

/** Words of the message [id] that come back into the field. They are given until [ComposerAction.Took] is heard. */
@Immutable
data class GivenBack(val id: String, val draft: Draft)

enum class ReachPhase {
    Live,

    /** The machine is there, and what it says about the thread has not all arrived. */
    Behind,
    Away,
}

/** Whether what is shown of the thread is what the machine says now: only then an answer may be given. [machine] is its name. */
@Immutable
data class ThreadReach(val phase: ReachPhase = ReachPhase.Live, val machine: String = "") {
    val name: String get() = machine.ifEmpty { "the machine" }

    val notice: String?
        get() = when (phase) {
            ReachPhase.Live -> null
            ReachPhase.Behind -> "Catching up with $name"
            ReachPhase.Away -> "Waiting for $name"
        }
}

/** T3's default, what new threads start with. */
const val DEFAULT_INTERACTION_MODE = "default"

enum class FollowUp { Queue, Steer }

@Immutable
data class RunActivity(val running: Boolean = false, val canSteer: Boolean = true, val followUp: FollowUp = FollowUp.Queue)

/** [anywhere] is true for the app's own commands; an agent's work only at the start of a message. */
@Immutable
data class SlashCommand(val name: String, val about: String, val anywhere: Boolean = false, val does: CommandDoes = CommandDoes.Insert)

/** What picking a command does: put it in the text, or something in the app. */
enum class CommandDoes { Insert, OpenModels, FreshSession, Fork, AddSecret, BeCaptain }

@Immutable
data class Skill(
    val name: String,
    val displayName: String? = null,
    val shortDescription: String? = null,
    val description: String? = null,
    val enabled: Boolean = true,
    val userInvocable: Boolean = true,
    /** Its instructions on the machine (SKILL.md), when the provider says. */
    val path: String? = null,
) {
    val shown: String get() = displayName ?: name
    val about: String get() = shortDescription ?: description.orEmpty()
}

/** What the machine found for an `@` word: threads ranked as the inbox search ranks them, then files. */
@Immutable
data class MentionHits(
    val query: String,
    val threads: List<Suggestion.Thread> = emptyList(),
    val paths: List<Suggestion.Path> = emptyList(),
    /** For a `#` word: the word asked for, and the project's pull requests that match it. */
    val pullsFor: String? = null,
    val pulls: List<Suggestion.Pull> = emptyList(),
    /** Why there may be more of them than were found. */
    val trouble: String? = null,
    /** Other machines and this machine's projects that the word names, as T3's `@` offers them. */
    val machines: List<Suggestion.Machine> = emptyList(),
    val projects: List<Suggestion.Project> = emptyList(),
)

@Immutable
data class Suggestions(
    val commands: List<SlashCommand> = listOf(ModelCommand),
    val skills: List<Skill> = emptyList(),
    val hits: MentionHits? = null,
)

/** T3's own `/model`. */
val ModelCommand = SlashCommand("model", "Switch model", anywhere = true, does = CommandDoes.OpenModels)

/** T3's: the words after it are asked in a new side chat (use-composer-command-menu.ts). */
val SideCommands = listOf(SlashCommand("side", "Ask a side question in a new side chat"), SlashCommand("btw", "Same as /side"))

/** T3's `/fork`, where there is a reply to fork from, and `/secret`, where the machine can keep one; `/secret` works inside a message. */
val ForkCommand = SlashCommand("fork", "Fork from the last response", does = CommandDoes.Fork)
val SecretCommand = SlashCommand("secret", "Add a key or password, kept out of chat", anywhere = true, does = CommandDoes.AddSecret)

/** [shown] is in the text as the user sees it, [wire] is what the agent gets in its place. */
@Immutable
data class Mention(val shown: String, val wire: String)

@Immutable
data class Draft(val text: String = "", val mentions: List<Mention> = emptyList()) {
    /** Both, this one first; neither takes the other's place. One name for two things is written out. */
    fun before(other: Draft): Draft {
        if (text.isBlank()) return other
        if (other.text.isBlank()) return this
        val clashes = mentions.any { m -> other.mentions.any { it.shown == m.shown && it.wire != m.wire } }
        val mine = if (clashes) Draft(wireText(this)) else this
        return Draft(mine.text + "\n\n" + other.text, (mine.mentions + other.mentions).distinct())
    }
}

enum class AttachmentKind { Image, File }

/** [remoteId]: it is on the machine, under this name, and can be sent. [path]: on the phone. [progress]: of a hundred. [problem]: why it is not there. */
@Immutable
data class Attachment(
    val id: String,
    val kind: AttachmentKind,
    val name: String,
    val tint: Int = 0,
    val uploading: Boolean = false,
    val mime: String = "",
    val size: Long = 0,
    val path: String? = null,
    val remoteId: String? = null,
    val progress: Int = 0,
    val problem: String? = null,
) {
    override fun toString() = "Attachment"
}

enum class SendMode { Start, Queue, Steer, Restart }

/** [id] is made once, at the tap, and kept for every retry. */
@Immutable
data class OutgoingMessage(
    val id: String,
    val draft: Draft,
    val attachments: List<Attachment> = emptyList(),
    val mode: SendMode = SendMode.Start,
    val state: SendState = SendState.Sending,
    /** The thread's, as it was at the tap. */
    val interactionMode: String = DEFAULT_INTERACTION_MODE,
    /** Why the machine refused it, or which machine it waits for. */
    val note: String = "",
    /** It is certain that the machine does not have it. */
    val canEdit: Boolean = true,
    /** The context chips that the words do not name, named before them, so that the agent reads them (ContextReferences.bind). */
    val references: String = "",
) {
    /** What the agent reads. */
    val text: String get() = references + wireText(draft)
}

/** The line under a sent message (PLAN.md 3.6, decision 008). */
enum class SendState {
    Sending,

    /** Stored, and the machine is not there. It has not left the phone. */
    Waiting,
    Sent,

    /** Sent, no word from the machine yet; the same command is tried again. */
    Retrying,

    /** Sent, and the machine was gone before it answered. It may have arrived; the same command goes again when the machine is back. */
    Unknown,

    /** The machine was asked and does not have it. */
    NotDelivered,

    /** Never left the phone, and does not leave by itself: it could not be kept, or a file of it did not come through. */
    NotSent,

    /** The machine said no. */
    Refused,

    /** What the phone kept of it is damaged. It is shown and not touched; the user may drop it. */
    Unreadable,

    /** Nothing to say any more. */
    Done,
}

sealed interface ComposerAction {
    data class SetRun(val run: RunSettings, val recents: List<ModelSelection>) : ComposerAction

    data class SaveDefaults(val run: RunSettings) : ComposerAction

    data class Favorite(val key: ModelKey, val on: Boolean) : ComposerAction

    data class Hide(val key: ModelKey, val on: Boolean) : ComposerAction

    /** Kept on the phone, also when the process dies. */
    data class SaveDraft(val draft: Draft) : ComposerAction

    /** A new one, or how far one is. Where the machine is made up: else the app's own pickers add them. */
    data class PutAttachment(val attachment: Attachment) : ComposerAction

    data class RemoveAttachment(val id: String) : ComposerAction

    data class RetryAttachment(val id: String) : ComposerAction

    data class Send(val message: OutgoingMessage) : ComposerAction

    /** Between compacting first and keeping the whole history, for the next send. */
    data object KeepHistory : ComposerAction

    /** Of a provider's subagent: its parent thread opens. */
    data object OpenParent : ComposerAction

    /** It does not go with the next message. */
    data class RemoveContext(val id: String) : ComposerAction

    /** The same message under the same id: never a second one (decisions 008 and 011). */
    data class Retry(val messageId: String) : ComposerAction

    /** Takes a message back into the composer; only where it is certain that the machine does not have it. Its words come as [ThreadSide.given]. */
    data class TakeBack(val messageId: String) : ComposerAction

    /** The field has the words of [ThreadSide.given], and its draft was saved with them. */
    data class Took(val id: String) : ComposerAction

    /** Drops a message that may have been delivered. Only after the user was told so. */
    data class Discard(val messageId: String) : ComposerAction

    /** Find threads and files for an `@` word, or with [pulls] the pull requests for a `#` word; the answer is [Suggestions.hits]. Null ends the search. */
    data class FindMentions(val query: String?, val pulls: Boolean = false) : ComposerAction

    /**
     * What a pick names in the text goes with the next message as its context record [id]: a pull request for a `#` word, whose
     * record is made of the machine's own words, or [record] as it is, such as a machine for an `@` word.
     */
    data class Attach(val id: String, val pull: Suggestion.Pull? = null, val record: kotlinx.serialization.json.JsonObject? = null) : ComposerAction

    /** The next message starts a fresh session. */
    data object FreshSession : ComposerAction

    /** `/clear` is taken back: the next message goes on in the current session. */
    data object KeepSession : ComposerAction

    /** `/captain` is picked: the thread becomes a captain now, a new one when it starts. */
    data object BeCaptain : ComposerAction

    /** A new thread starts as an ordinary one after all. */
    data object StayOrdinary : ComposerAction

    /** The thread is forked from its last reply. [done] hears at once whether it is. */
    class ForkLatest(val done: (Boolean) -> Unit) : ComposerAction

    /** The instructions of a skill, from its file on the machine: null when they are not there whole. [done] on the main thread. */
    class ReadSkill(val path: String, val done: (String?) -> Unit) : ComposerAction

    /** A secret goes to a file of the machine's, not into the chat. [done] on the main thread. */
    class KeepSecret(val secret: SecretGiven, val done: (SecretKept) -> Unit) : ComposerAction

    /** [requests] closed without an answer: their files go with the next message instead (T3 `returnUnsentAnswersToThreadDraft`). */
    data class ReturnFiles(val requests: Set<String>) : ComposerAction

    /** What stands in the card of [requestId], by question, so that it is there again when the thread is; none: nothing is kept. */
    data class KeepAnswers(val requestId: String, val answers: Map<String, KeptAnswer>) : ComposerAction

    /** A queued message is edited here, and files can be added to it; null: the edit is over, and what was added and not taken goes. */
    data class EditQueued(val messageId: String?) : ComposerAction

    /** [seen] is the request as it was on the screen: an answer never goes to a newer one, nor to one that says something else by now. */
    data class Answer(val seen: PendingRequest, val answer: RequestAnswer) : ComposerAction

    /** Sent while [seen] waits: the waiting approvals are declined first, then [message] steers (T3 declineBeforeDispatch). */
    data class Redirect(val seen: ApprovalRequest, val message: OutgoingMessage) : ComposerAction
}
