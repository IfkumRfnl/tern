package dev.terncode.feature.composer.request

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Rect
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuAlign
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.feature.composer.attach
import dev.terncode.feature.composer.ComposerControl
import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalKind
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.QuestionChoice
import dev.terncode.feature.composer.model.Question
import dev.terncode.feature.composer.model.QuestionForm
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.answerable
import dev.terncode.feature.composer.model.ThreadReach
import dev.terncode.feature.composer.model.answerNotice
import dev.terncode.feature.composer.model.canDismiss
import dev.terncode.feature.composer.model.hasNoWords
import dev.terncode.feature.composer.model.moreOptions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/** What the request card shows and does. Every answer carries the id of the request the user saw. Main thread. */
@Stable
class RequestControl(internal val composer: ComposerControl) {
    private val store get() = composer.store

    private val forms = mutableStateMapOf<Any, QuestionForm>()

    /** The questions that were on the screen, as last seen: what was put in for them comes back when they close unanswered. */
    private val seen = LinkedHashMap<String, QuestionsRequest>()
    /** Changed since it was last given to be kept. */
    private val unkept = LinkedHashMap<String, QuestionForm>()
    internal var changes by mutableIntStateOf(0)
        private set

    /** Closed without an answer, and their files are back already. */
    private val returned = HashSet<String>()
    private var folded by mutableStateOf<Any?>(null)

    /** What was typed as an answer, by request and question: it is offered again if it did not get through, or the request changed under it. */
    private val typed = HashMap<String, String>()
    private var typing = ""

    /** The request to show, or null. A tap is in the state when it returns: the card is gone with it, and comes back if the answer did not get through. */
    val shown: PendingRequest?
        get() = composer.state.request?.takeIf { it.answered != AnswerState.Sending && it.answered != AnswerState.Sent }

    internal val reach: ThreadReach get() = composer.state.thread.reach

    /** Null where [r] may be answered: else what is said instead of the buttons. */
    internal fun notice(r: PendingRequest): String? = answerNotice(r, reach)

    /** It asks what it asked when it was seen. */
    internal fun isCurrent(r: PendingRequest) = shown?.asked == r.asked

    /** An answer goes to the very request that was on the screen, as it was there, or nowhere; and that is said. */
    private fun answer(r: PendingRequest, answer: RequestAnswer): Boolean {
        val now = composer.state.request
        if (now?.asked != r.asked) return refused(if (now?.id == r.id) "The request has changed" else "That request is over")
        // The second tap of two.
        if (!isCurrent(r)) return false
        if (now != null) notice(now)?.let { return refused(it) }
        composer.leaveAnswer()
        store.send(ComposerAction.Answer(r, answer))
        return true
    }

    private fun refused(words: String): Boolean {
        composer.overlays.toast(words)
        return false
    }

    /** Whether it was handed over. */
    fun decide(r: ApprovalRequest, decision: Decision, feedback: String? = null): Boolean {
        // Nothing was read, so nothing can be allowed.
        if (hasNoWords(r) && decision != Decision.Decline && decision != Decision.Cancel) return false
        return answer(r, RequestAnswer.Decided(decision, feedback))
    }

    /** [key]: whose words are offered again. */
    private fun write(key: String, label: String, initial: String, give: (String) -> Boolean) {
        typing = key
        composer.answer(label, typed[key] ?: initial) { words ->
            if (typed.size > MOST_TYPED) typed.clear()
            typed[key] = words
            give(words)
        }
    }

    /** Every question of [r] at once, as T3 does. */
    internal fun dismiss(r: QuestionsRequest) {
        if (canDismiss(r)) answer(r, RequestAnswer.Dismissed)
    }

    internal fun more(r: ApprovalRequest, whole: Boolean, at: Rect) {
        val isOpen = answerable(r) && notice(r) == null
        val items = if (!isOpen) emptyList() else moreOptions(r, whole && !hasNoWords(r)).map { o ->
            MenuItem.Action(o.label, Icons.Check, o.warning) { decide(r, o.decision) }
        }
        val copy = MenuItem.Action(if (r.kind == ApprovalKind.Command) "Copy command" else "Copy", Icons.Copy) { composer.host.copy(r.copyText()) }
        val why = MenuItem.Action("Deny and say why", Icons.Thought) { sayWhy(r) }
        val answers = if (isOpen) listOf(why) else emptyList()
        composer.overlays.openMenu(at, items + copy + answers, MenuPlace(MenuAlign.End, up = true))
    }

    private fun ApprovalRequest.copyText() = if (kind == ApprovalKind.FileChange) files.joinToString("\n") { it.path } else text

    internal fun sayWhy(r: ApprovalRequest) {
        if (!isCurrent(r)) return
        write(r.id, "Deny and say why", "") { decide(r, Decision.Decline, it.trim()) }
    }

    private fun isOpen(r: QuestionsRequest) = answerable(r) && notice(r) == null

    internal fun form(r: QuestionsRequest): QuestionForm =
        forms[r.asked] ?: QuestionForm(r.questions).with(composer.state.thread.answers[r.id].orEmpty())

    private fun put(r: QuestionsRequest, f: QuestionForm) {
        forms[r.asked] = f
        unkept[r.id] = f
        changes++
    }

    /** As in T3 a tap only marks: the answers go with Submit. */
    internal fun pick(r: QuestionsRequest, q: Question, choice: QuestionChoice) {
        if (!isCurrent(r) || !isOpen(r)) return
        val before = form(r)
        val after = before.toggle(q, choice)
        put(r, after)
        // The user's own words, which the choice replaces, go to the draft and not away (T3 `displacedCustomAnswer`).
        if (after.draft(q).custom != before.draft(q).custom) composer.append(listOfNotNull(before.typed(q)))
    }

    /**
     * Questions that closed without an answer, wherever that was: their typed answers and files go with the next message
     * (T3 `returnUnsentAnswersToThreadDraft`).
     */
    internal fun closed(unanswered: Set<String>) {
        val new = unanswered - returned
        if (new.isEmpty()) return
        returned += new
        store.send(ComposerAction.ReturnFiles(new))
        for (id in new) {
            unkept -= id
            val form = seen.remove(id)?.let { r -> forms.remove(r.asked)?.let { f -> r.questions.mapNotNull(f::typed) } }
            // It may have closed while another thread was open, or the app was not there.
            val kept = composer.state.thread.answers[id]
            composer.append(form ?: kept?.values?.mapNotNull { it.words }.orEmpty())
            if (kept != null) store.send(ComposerAction.KeepAnswers(id, emptyMap()))
        }
    }

    /** What was put in outlives the screen: the thread may be left before it is sent (T3 keeps `userInputDraftsByRequestKeyAtom` beside the screens). */
    internal fun keep() {
        val all = unkept.toList()
        unkept.clear()
        for ((id, form) in all) store.send(ComposerAction.KeepAnswers(id, form.keep()))
    }

    /** The words typed under [q]'s choices. Kept while the machine is away, as the field keeps them; Submit waits. */
    internal fun write(r: QuestionsRequest, q: Question, text: String) {
        if (!isCurrent(r)) return
        val f = form(r)
        if (f.draft(q).custom.orEmpty() != text) put(r, f.write(q, text))
    }

    /** Files for the answer to [q], as T3's question attachments: from the phone's pickers. */
    internal fun attach(r: QuestionsRequest, q: Question) = composer.overlays.attach("Add to answer") { kind ->
        if (!composer.host.pickFor(r.id, q.id, kind)) composer.overlays.toast("Files cannot be attached here")
    }

    internal fun removeFile(id: String) = composer.removeAttachment(id)

    internal fun retryFile(id: String) = composer.retryAttachment(id)

    /** Whether the card is folded to its bar. Another request opens again. */
    internal fun isFolded(r: PendingRequest) = folded == r.asked

    internal fun fold(r: PendingRequest, fold: Boolean) {
        folded = if (fold) r.asked else null
    }

    internal fun submit(r: QuestionsRequest): Boolean {
        if (!isOpen(r)) return false
        return form(r).answers(r.files)?.let { answer(r, RequestAnswer.Answers(it, r.files)) } ?: false
    }

    /** Another request, or none: an answer that was being written to the old one leaves the field. */
    internal fun changed() {
        (shown as? QuestionsRequest)?.let { r ->
            seen.put(r.id, r)?.takeIf { it.asked != r.asked }?.let { forms -= it.asked }
            if (seen.size > MOST_TYPED) seen.remove(seen.keys.first())?.let { forms -= it.asked }
        }
        val words = composer.text.text.toString()
        if (composer.answering != null && words.isNotBlank()) typed[typing] = words
        composer.leaveAnswer()
    }

    private companion object {
        const val MOST_TYPED = 20
    }
}

private const val KEEP_MS = 300L

@Composable
fun rememberRequests(composer: ComposerControl): RequestControl {
    val control = remember(composer) { RequestControl(composer) }
    LaunchedEffect(control) { snapshotFlow { control.shown?.asked }.collect { control.changed() } }
    LaunchedEffect(control) { snapshotFlow { control.composer.state.thread.unanswered }.collect(control::closed) }
    LaunchedEffect(control) {
        snapshotFlow { control.changes }.drop(1).collectLatest {
            delay(KEEP_MS)
            control.keep()
        }
    }
    DisposableEffect(control) { onDispose(control::keep) }
    return control
}
