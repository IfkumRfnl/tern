package dev.terncode.feature.composer.model

import androidx.compose.runtime.Immutable
import dev.terncode.design.text.PlainText

/** What the agent waits for. Another request has another [id]. */
@Immutable
sealed interface PendingRequest {
    val id: String

    /** What became of an answer that was given. */
    val answered: AnswerState

    /** Everything that is asked: what an answer agrees to. A request that says something else is another one, also under the same id. */
    val asked: Any
}

enum class AnswerState {
    /** None yet. */
    Open,

    /** Tapped, or stored and on its way: the card is gone. */
    Sending,

    /** Stored, and the machine is not there: the card says that it waits. */
    Waiting,

    /** With the machine: the card is gone. */
    Sent,

    /** No word from the machine; it may have arrived. The card says so and offers nothing. */
    Unknown,

    /** Never left the phone (decision 008, 12). It can be given again. */
    NotSent,

    /** The machine was asked and does not have it. It can be given again. */
    NotDelivered,
}

/** Whether a word of the user stands, so that there can be no second one. */
val AnswerState.stands: Boolean get() = this != AnswerState.Open && this != AnswerState.NotSent && this != AnswerState.NotDelivered

enum class ApprovalKind { Command, FileRead, FileChange, Permission, Other }

/** T3's decisions. */
enum class Decision(val wire: String) {
    Accept("accept"),
    AcceptForSession("acceptForSession"),
    AcceptAlways("acceptAlways"),
    Decline("decline"),
    Cancel("cancel"),
}

@Immutable
data class ApprovalOption(val decision: Decision, val label: String, val warning: String? = null)

@Immutable
data class ChangedFile(val path: String, val added: Int, val removed: Int)

/** [text] is the command, path or other words that are asked about; [place] is where, for example `harbor-api`. */
@Immutable
data class ApprovalRequest(
    override val id: String,
    val kind: ApprovalKind,
    val text: String,
    val why: String = "",
    val place: String = "",
    val files: List<ChangedFile> = emptyList(),
    val offer: ApprovalOffer = ApprovalOffer(),
    override val answered: AnswerState = AnswerState.Open,
) : PendingRequest {
    override val asked: Any get() = listOf(id, kind, text, why, files, offer)
}

/** Why a thread with full access asks all the same: T3's `fullAccessOverride`, in T3's words. */
enum class AccessOverride(val wire: String, val words: String) {
    AskRule(
        "ask_rule",
        "Full access skips approvals, but an ask rule in the agent's own settings matches this action, so it still asks. Remove or narrow that rule to stop these prompts.",
    ),
    ProviderCheck(
        "provider_check",
        "Full access skips approvals, but the agent still stops for a few safety checks of its own that no setting can skip, such as a delete whose path it can't verify. " +
            "T3 Code can't turn these off, so check the request and approve it if it's what you expect.",
    ),

    /** Of a newer server; the words are ours. */
    Other("", "Full access skips approvals, but the agent asks about this one. Check the request."),
    ;

    companion object {
        fun of(wire: String?): AccessOverride? = wire?.let { w -> entries.firstOrNull { it.wire == w } ?: Other }
    }
}

/**
 * [options] as the provider gave them, or null for the usual ones. Not [live]: the agent that asked is gone. [feedback]: a
 * refusal may say why (T3's `supportsFeedback`).
 */
@Immutable
data class ApprovalOffer(val options: List<ApprovalOption>? = null, val live: Boolean = true, val override: AccessOverride? = null, val feedback: Boolean = false)

@Immutable
data class QuestionChoice(val label: String, val about: String = "", val value: String? = null)

@Immutable
data class Question(
    val id: String,
    val text: String,
    val about: String = "",
    val choices: List<QuestionChoice> = emptyList(),
    val rules: QuestionRules = QuestionRules(),
)

/** [required] is null where the provider does not say. [minSelections]: the fewest choices a non-empty multi-select answer may check. */
@Immutable
data class QuestionRules(
    val multi: Boolean = false,
    val allowsOther: Boolean = true,
    val initial: String? = null,
    val required: Boolean? = null,
    val minSelections: Int? = null,
)

@Immutable
data class QuestionsRequest(
    override val id: String,
    val questions: List<Question>,
    override val answered: AnswerState = AnswerState.Open,
    val offer: QuestionOffer = QuestionOffer(),
    /** What the user attached to each question, by its id (T3's `attachmentsByQuestionId`). */
    val files: Map<String, List<Attachment>> = emptyMap(),
) : PendingRequest {
    override val asked: Any get() = listOf(id, questions, offer)
}

/**
 * [dismissible]: the agent did not stop for it, so it may be put away without an answer (T3's response mode `message`).
 * Not [live]: the agent that asked is gone. As in T3 such a question can still be dismissed.
 */
@Immutable
data class QuestionOffer(val dismissible: Boolean = false, val live: Boolean = true)

@Immutable
sealed interface RequestAnswer {
    data class Decided(val decision: Decision, val feedback: String? = null) : RequestAnswer

    /** One entry per answered question: a text or a list of texts. [model]: who goes on with it, where that is another than the thread's. */
    data class Answers(val byQuestion: Map<String, QuestionAnswer>, val files: Map<String, List<Attachment>> = emptyMap(), val model: ModelSelection? = null) : RequestAnswer

    /** T3's `thread.user-input.dismiss`: the question goes away without an answer. */
    data object Dismissed : RequestAnswer
}

@Immutable
sealed interface QuestionAnswer {
    data class One(val text: String) : QuestionAnswer
    data class Many(val texts: List<String>) : QuestionAnswer
}

fun approvalTitle(r: ApprovalRequest): String = when (r.kind) {
    ApprovalKind.Command -> "Run this command?"
    ApprovalKind.FileRead -> "Read this file?"
    ApprovalKind.FileChange -> when (r.files.size) {
        0 -> "Change files?"
        1 -> "Change 1 file?"
        else -> "Change ${r.files.size} files?"
    }
    ApprovalKind.Permission, ApprovalKind.Other -> "Allow this?"
}

/** Whether the card may still be answered from. */
fun answerable(r: PendingRequest): Boolean = !r.answered.stands && when (r) {
    is ApprovalRequest -> r.offer.live
    is QuestionsRequest -> r.offer.live
}

/** There is nothing to read, so there is nothing that could be allowed. */
fun hasNoWords(r: ApprovalRequest): Boolean = r.text.isBlank() && r.files.isEmpty()

/** Whether the question may be put away without an answer. Never while an earlier word about it is unconfirmed. */
fun canDismiss(r: PendingRequest): Boolean = r is QuestionsRequest && r.offer.dismissible && !r.answered.stands

/** What the card says instead of its buttons; null where it may be answered. */
fun answerNotice(r: PendingRequest, reach: ThreadReach): String? = when {
    r.answered == AnswerState.Unknown -> "Your answer is not confirmed yet"
    r.answered == AnswerState.Waiting -> "Your answer waits for ${reach.name}"
    r.answered.stands -> "Your answer is on its way"
    else -> reach.notice
}

/**
 * The choices besides Deny and Allow once: what the overflow offers. What allows it, for now or for good, needs the
 * [whole] of it in sight, like Allow.
 */
fun moreOptions(r: ApprovalRequest, whole: Boolean): List<ApprovalOption> {
    if (!answerable(r)) return emptyList()
    val given = r.offer.options ?: listOf(UsualMore)
    return given.filter {
        when (it.decision) {
            Decision.Accept, Decision.Decline -> false
            Decision.AcceptForSession, Decision.AcceptAlways -> whole
            Decision.Cancel -> true
        }
    }
}

/** T3's own label. How far it reaches is the provider's business: nothing more is said about it. */
private val UsualMore = ApprovalOption(Decision.AcceptForSession, "Allow session")

/** Whether one tap may allow it: the provider offers that and nothing about it stays unseen. */
fun offersAllow(r: ApprovalRequest): Boolean = r.offer.options?.any { it.decision == Decision.Accept } ?: true

fun offersDeny(r: ApprovalRequest): Boolean = r.offer.options?.any { it.decision == Decision.Decline } ?: true

/** The most files that stand on the card, all of them visible without scrolling. */
const val FILES_ON_CARD = 4

/** More than this is not even measured: no card shows it whole. */
private const val LONGEST_ON_CARD = 2_000

/**
 * Can the text stand on the card as what it is? What the card then draws must also fit it, which only the layout
 * knows. Nothing to read (an empty command) is nothing to allow.
 */
fun showsItself(r: ApprovalRequest): Boolean = when (r.kind) {
    ApprovalKind.FileChange ->
        r.files.isNotEmpty() && r.files.size <= FILES_ON_CARD && r.files.all { PlainText.lineShowsItself(it.path) }
    else -> r.text.length <= LONGEST_ON_CARD && PlainText.linesShowThemselves(r.text)
}
