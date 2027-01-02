package dev.terncode.feature.cards

import androidx.compose.runtime.Immutable
import dev.terncode.design.components.AskedChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What a thread puts above the composer besides approvals and questions. Secrets pass through once and are kept nowhere. */
@Immutable
sealed interface ThreadCard {
    val id: String

    /** An agent asks for something that only the user has. [note] says who gets to see it. */
    data class Secret(override val id: String, val label: String, val reason: String, val link: String?, val fields: List<SecretField>, val note: String, val sources: List<SecretSource>) : ThreadCard

    /** A report that the agent wrote for T3's makers. */
    data class Feedback(override val id: String, val lines: List<Pair<String, String>>, val hasConversation: Boolean) : ThreadCard

    /** The agent asks for a link to another machine. */
    data class Link(override val id: String, val title: String, val reason: String, val hint: String, val environmentId: String = "", val url: String = "", val access: String = "") : ThreadCard

    /** The agent asks for the thread to go on on another machine. */
    data class Move(override val id: String, val environmentId: String, val label: String, val projectId: String) : ThreadCard

    /** The thread is on its way to another machine, is there, or did not get there. [to]: where it goes on. */
    data class Moving(override val id: String, val state: MoveState, val label: String, val environmentId: String, val to: String, val trouble: String) : ThreadCard {
        /** The copy that is left takes no messages. */
        val closes: Boolean get() = state == MoveState.Departing || state == MoveState.Departed
    }

    /** It came from another machine over a limited link. */
    data class Adopt(override val id: String, val label: String) : ThreadCard

    /** A usage limit ended the run. */
    /** [adminRequest]: a ChatGPT workspace limit, with the request for its admin (T3 UsageLimitRecoveryCard); [passed]: the reset is behind. */
    data class Limit(override val id: String, val words: String, val resets: String, val canSchedule: Boolean, val resumes: Boolean, val snoozed: Boolean, val manage: String?, val adminRequest: String? = null, val passed: Boolean = false) : ThreadCard

    /**
     * A thread below this one asks for approval, answerable here (T3's `ChildThreadApprovals`). [heading]: what it asks,
     * "Run this command?"; [text] all of it. [choices]: every one that the provider offers, none where the agent that
     * asked is gone. [warning]: the provider's own words.
     */
    data class ChildApproval(
        override val id: String,
        val threadId: String,
        val requestId: String,
        val title: String,
        val heading: String,
        val why: String,
        val text: String,
        val choices: List<AskedChoice>,
        val warning: String? = null,
    ) : ThreadCard

    /** A thread that this captain runs asks something, answerable here. No [questions]: only in the thread itself. */
    data class ChildQuestion(override val id: String, val threadId: String, val requestId: String, val title: String, val questions: List<AskedQuestion>, val live: Boolean) : ThreadCard

    /** A thread below this one waits for an answer. */
    data class Child(override val id: String, val title: String, val approval: Boolean, val side: Boolean = false) : ThreadCard

    /** An MCP server of the agent's wants a sign-in. */
    data class SignIn(override val id: String, val server: String, val providerThreadId: String) : ThreadCard

    /** The thread's worktree is being made ready. */
    data class Preparing(override val id: String, val view: SetupView) : ThreadCard

    /** The thread's worktree could not be made ready; [id] is the run's. */
    data class Setup(override val id: String, val hasDetails: Boolean = false) : ThreadCard

    /** Somebody who was let in by a link has written. */
    data class Guest(override val id: String, val name: String, val text: String, val files: List<String>) : ThreadCard

    /** It was asked to stop and goes on. */
    data class Stuck(override val id: String) : ThreadCard
}

/** One question of a thread. [multi]: any number of [choices], at least [least]. [own]: words of the user's own answer it too. */
@Immutable
data class AskedQuestion(val id: String, val text: String, val about: String, val choices: List<AskedAnswer>, val multi: Boolean, val least: Int, val own: Boolean, val required: Boolean)

@Immutable
data class AskedAnswer(val value: String, val label: String, val about: String)

/** One step of making a worktree ready. [from], [to]: on the machine's clock, 0 while they are not known. [tail]: the end of what its script says. */
@Immutable
data class SetupStage(val title: String, val state: StageState, val detail: String, val from: Long = 0, val to: Long = 0, val tail: List<String> = emptyList(), val isScript: Boolean = false)

enum class StageState { Waiting, Running, Done, Skipped, Warned, Failed }

enum class SetupPhase { Running, Done, Failed, Cancelled }

/** How the thread's worktree is made ready, or was. [canCancel]: the agent has not begun; [canWorkLocally]: and its message can go to the project's own folder. */
@Immutable
data class SetupView(
    val phase: SetupPhase,
    val stages: List<SetupStage>,
    val from: Long = 0,
    val to: Long = 0,
    val error: String = "",
    val script: String = "",
    val canCancel: Boolean = false,
    val canWorkLocally: Boolean = false,
) {
    val failed: Boolean get() = phase == SetupPhase.Failed || stages.any { it.state == StageState.Failed }
}

enum class MoveState { Pending, Departing, Departed, Failed }

/** [key] is empty where there is only one. */
@Immutable
/** [key]: empty for a request of one value without a name of its own. */
data class SecretField(val key: String, val label: String, val placeholder: String, val hidden: Boolean, val optional: Boolean = false)

/** A key pasted into the composer goes to the card that waits for one, not into the message. Of the main thread. */
class SecretPastes {
    private val takers = ArrayList<(String) -> Boolean>()

    /** The newest card with an empty hidden field took it. */
    fun give(value: String): Boolean = takers.asReversed().any { it(value) }

    fun add(taker: (String) -> Boolean) {
        takers += taker
    }

    fun remove(taker: (String) -> Boolean) {
        takers -= taker
    }
}

@Immutable
data class SecretSource(val id: String, val label: String, val placeholder: String) {
    /** `op://vault/item/field`, also with a section between. */
    fun takes(reference: String) = reference.length <= 1024 && REFERENCE.matches(reference)

    private companion object {
        const val NAME = "[A-Za-z0-9._-](?:[A-Za-z0-9 ._-]*[A-Za-z0-9._-])?"
        val REFERENCE = Regex("op://$NAME(?:/$NAME){2,3}(?:\\?[a-z-]+=[A-Za-z0-9_-]+)?")
    }
}

/** [secretRef]: answered by a reference into a secret provider. */
sealed interface CardAnswer {
    class Secret(val values: Map<String, String>) : CardAnswer {
        override fun toString() = "Secret"
    }

    class Reference(val source: String, val reference: String) : CardAnswer {
        override fun toString() = "Reference"
    }

    data object Decline : CardAnswer

    /** By question; those of a question that takes several go as a list. */
    data class Answers(val one: Map<String, String>, val many: Map<String, List<String>>) : CardAnswer

    /** The machine and a code that counts once. */
    class Link(val environmentId: String, val label: String, val urls: List<String>, val access: String, val code: String) : CardAnswer {
        override fun toString() = "Link"
    }
    data class Linked(val environmentId: String) : CardAnswer
    data object Pass : CardAnswer
    data object Keep : CardAnswer
    data object Retry : CardAnswer

    /** Not now; nobody is told. */
    data object Later : CardAnswer
    data class Feedback(val conversation: Boolean) : CardAnswer
    data class Resume(val on: Boolean) : CardAnswer
    data class Snooze(val on: Boolean) : CardAnswer
    data object ForceStop : CardAnswer

    /** Not in a worktree: the setup is cancelled and the message goes to a new thread in the project's folder. */
    data object WorkLocally : CardAnswer

    /** Of a child's approval: [decision] as T3 writes it. */
    data class Decide(val decision: String) : CardAnswer
}

/** Main thread. */
interface CardsSource {
    /** The first is shown. */
    val cards: StateFlow<List<ThreadCard>>

    /** What is known of the making of the worktree, also when it is over and there was something to say of it. */
    val setup: StateFlow<SetupView?> get() = NO_SETUP

    /** Null when the machine took it, else what the user is told. */
    suspend fun answer(card: ThreadCard, answer: CardAnswer): String?
}

private val NO_SETUP: StateFlow<SetupView?> = MutableStateFlow(null)
