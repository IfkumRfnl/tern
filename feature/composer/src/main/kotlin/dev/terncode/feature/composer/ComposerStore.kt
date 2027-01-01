package dev.terncode.feature.composer

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.ModelKey
import dev.terncode.feature.composer.model.OutgoingMessage

/** The state as the screen shows it. What [send] changes is shown in the next frame, not a trip through a flow later. */
@Stable
class ComposerStore(private val source: ComposerSource) {
    var state: ComposerState by mutableStateOf(source.state.value)
        private set

    fun send(action: ComposerAction) {
        source.dispatch(action)
        state = source.state.value
    }

    /** For what was changed past [send]. */
    fun refresh() {
        state = source.state.value
    }

    suspend fun follow() {
        source.state.collect { state = it }
    }
}

enum class PickKind { Photos, Camera, Files }

/** Stop for the run that goes on. [busy]: it was asked to stop and has not yet. */
class Stopper(val busy: Boolean, val stop: () -> Unit)

/** Has a thread that stopped go on. [busy]: it was asked to and has not yet. */
class Resumer(val busy: Boolean, val resume: () -> Unit)

/** The app around the composer: what it cannot do itself. Main thread. */
interface ComposerHost {
    /** [put] adds an attachment, or replaces the one with the same id (the upload went on). */
    fun pick(kind: PickKind, put: (Attachment) -> Unit)

    /** Files for the answer to question [questionId] of request [requestId] (T3's question attachments); false where the screen has no pickers. */
    fun pickFor(requestId: String, questionId: String, kind: PickKind): Boolean = false

    /** Files for the queued message [messageId], which is being edited; false where the screen has no pickers. */
    fun pickQueued(messageId: String, kind: PickKind): Boolean = false

    /** [text] as a file [name] of the message (a large paste), or of the queued one being edited; false where the screen cannot attach. */
    fun attachText(name: String, text: String, queued: String? = null): Boolean = false

    /** A card of the thread waits for a secret and took [value] (T3 `fillPendingSecretRequest`); [taken] comes once the field may change. */
    fun fillSecret(value: String, taken: () -> Unit): Boolean = false

    /** Whether a message can leave now; says itself why not. Asked before the composer is emptied. */
    fun canSend(): Boolean = true

    /** `/usage-limits` alone: the provider's limits are shown here, not asked of the agent (T3 ComposerUsageLimits). False: not here. */
    fun openUsage(): Boolean = false

    /** A message leaves: the field is emptied next, and then [sent] has the message. */
    fun leaves() = Unit

    /** The message is on its way: the thread scrolls to it, a new thread opens. [words]: where its first line stood in the field, in the window. */
    fun sent(message: OutgoingMessage, words: Offset?)

    fun openChanges(request: ApprovalRequest)

    fun copy(text: String)

    /**
     * A quote chip of the draft was tapped (T3 AssistantCitationSheet): [comment] gives it another comment, false where the
     * message would be too long; [remove] takes it out of the draft.
     */
    fun openQuote(href: String, comment: (String) -> Boolean, remove: () -> Unit) = Unit

    /** On a keyboard with keys: Enter sends, else Ctrl and Enter. */
    val enterSends: Boolean get() = true

    /** Null where nobody listens. */
    val dictation: Dictation? get() = null

    /** Where [model] hears, and what is said can go along as sound; null where it becomes text. */
    fun sound(model: ModelKey): SoundAsked? = null

    /** The new thread's project folder in Files (T3 DraftThreadHeader `NewTaskFiles`); null where there is none. */
    val files: (() -> Unit)? get() = null
}
