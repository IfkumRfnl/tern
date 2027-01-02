package dev.terncode.feature.composer.fake

import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Attachment
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.GivenBack
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.ComposerSource
import dev.terncode.feature.composer.model.ComposerState
import dev.terncode.feature.composer.model.MentionHits
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.model.SecretKept
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.model.Suggestions
import dev.terncode.feature.composer.search.Suggestion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

enum class FakeNet { Good, Slow, Lost }

/** A thread's composer without a server: everything answers after the prototype's times. */
class FakeComposerSource(
    first: ComposerState,
    private val scope: CoroutineScope,
    private val net: FakeNet = FakeNet.Good,
) : ComposerSource {
    private val flow = MutableStateFlow(first)
    override val state: StateFlow<ComposerState> get() = flow

    /** Everything that was asked for, for the tests. */
    val heard = ArrayList<ComposerAction>()

    override fun dispatch(action: ComposerAction) {
        heard += action
        when (action) {
            is ComposerAction.SetRun -> change { it.copy(run = action.run, models = it.models.copy(recents = action.recents)) }
            is ComposerAction.SaveDefaults -> change { it.copy(defaults = action.run) }
            is ComposerAction.Favorite -> change {
                it.copy(models = it.models.copy(favorites = if (action.on) listOf(action.key) + (it.models.favorites - action.key) else it.models.favorites - action.key))
            }
            is ComposerAction.Hide -> change {
                it.copy(models = it.models.copy(hidden = if (action.on) it.models.hidden + action.key else it.models.hidden - action.key))
            }
            is ComposerAction.SaveDraft -> change { it.copy(thread = it.thread.copy(draft = action.draft)) }
            is ComposerAction.RemoveContext -> change { s -> s.copy(thread = s.thread.copy(context = s.thread.context.filter { it.id != action.id })) }
            ComposerAction.KeepHistory -> change { s -> s.copy(thread = s.thread.copy(compact = s.thread.compact?.let { it.copy(keepsAll = !it.keepsAll) })) }
            is ComposerAction.Send -> {
                change { it.copy(thread = it.thread.copy(outgoing = it.thread.outgoing + action.message, attachments = it.thread.attachments - action.message.attachments.toSet())) }
                scope.launch { deliver(action.message.id, net) }
            }
            is ComposerAction.Retry -> {
                mark(action.messageId, SendState.Sending)
                scope.launch { deliver(action.messageId, if (net == FakeNet.Lost) FakeNet.Lost else FakeNet.Good) }
            }
            is ComposerAction.TakeBack -> {
                val taken = flow.value.outgoing.firstOrNull { it.id == action.messageId }
                outgoing { all -> all.filter { it.id != action.messageId } }
                if (taken != null) change { it.copy(thread = it.thread.copy(given = GivenBack(taken.id, taken.draft))) }
            }
            is ComposerAction.Took -> change { if (it.thread.given?.id == action.id) it.copy(thread = it.thread.copy(given = null)) else it }
            is ComposerAction.Discard -> outgoing { all -> all.filter { it.id != action.messageId } }
            is ComposerAction.FindMentions -> find(action.query.takeUnless { action.pulls })
            is ComposerAction.Redirect -> {
                dispatch(ComposerAction.Answer(action.seen, RequestAnswer.Decided(Decision.Decline)))
                dispatch(ComposerAction.Send(action.message))
            }
            is ComposerAction.Answer -> {
                answered(action.seen.id, AnswerState.Sending)
                scope.launch {
                    delay(ANSWER_MS)
                    change { if (it.request?.id == action.seen.id) it.copy(thread = it.thread.copy(request = null)) else it }
                }
            }
            is ComposerAction.PutAttachment -> attachments { all -> if (all.any { it.id == action.attachment.id }) all.map { if (it.id == action.attachment.id) action.attachment else it } else all + action.attachment }
            is ComposerAction.RemoveAttachment -> attachments { all -> all.filter { it.id != action.id } }
            is ComposerAction.RetryAttachment -> attachments { all -> all.map { if (it.id == action.id) it.copy(problem = null, remoteId = it.id) else it } }
            is ComposerAction.ForkLatest -> action.done(state.value.suggest.commands.any { it.name == "fork" })
            is ComposerAction.ReadSkill -> action.done(null)
            is ComposerAction.KeepSecret -> action.done(SecretKept(null, "Could not save the secret. Try again."))
            is ComposerAction.ReturnFiles, is ComposerAction.EditQueued -> Unit
            is ComposerAction.KeepAnswers -> change { it.copy(thread = it.thread.copy(answers = if (action.answers.isEmpty()) it.thread.answers - action.requestId else it.thread.answers + (action.requestId to action.answers))) }
            ComposerAction.FreshSession, ComposerAction.KeepSession, ComposerAction.BeCaptain, ComposerAction.StayOrdinary, ComposerAction.OpenParent, is ComposerAction.Attach -> Unit
        }
    }

    private fun attachments(f: (List<Attachment>) -> List<Attachment>) = change { it.copy(thread = it.thread.copy(attachments = f(it.thread.attachments))) }

    fun answered(id: String, to: AnswerState) = change { s ->
        val r = s.request?.takeIf { it.id == id } ?: return@change s
        val next = when (r) {
            is ApprovalRequest -> r.copy(answered = to)
            is QuestionsRequest -> r.copy(answered = to)
        }
        s.copy(thread = s.thread.copy(request = next))
    }

    fun change(f: (ComposerState) -> ComposerState) {
        flow.value = f(flow.value)
    }

    private fun outgoing(f: (List<OutgoingMessage>) -> List<OutgoingMessage>) =
        change { it.copy(thread = it.thread.copy(outgoing = f(it.thread.outgoing))) }

    private fun mark(id: String, to: SendState) = outgoing { all -> all.map { if (it.id == id) it.copy(state = to) else it } }

    private suspend fun deliver(id: String, net: FakeNet) {
        when (net) {
            FakeNet.Good -> delay(420)
            FakeNet.Slow -> {
                delay(1200)
                mark(id, SendState.Retrying)
                delay(3000)
            }
            FakeNet.Lost -> {
                delay(1400)
                mark(id, SendState.NotDelivered)
                return
            }
        }
        mark(id, SendState.Sent)
        delay(1600)
        mark(id, SendState.Done)
    }

    private fun find(query: String?) {
        if (query == null) return
        scope.launch {
            delay(FIND_MS)
            val threads = Threads.filter { query.isNotEmpty() && it.label.contains(query, ignoreCase = true) }
            val paths = Paths.filter { it.path.contains(query, ignoreCase = true) }
            change { it.copy(suggest = it.suggest.copy(hits = MentionHits(query, threads, paths))) }
        }
    }

    companion object {
        private const val ANSWER_MS = 650L
        private const val FIND_MS = 40L
        val suggest = Suggestions(FakeCatalog.commands, FakeCatalog.skills)
        private val Threads = listOf("Trim cold start on the worker", "Tidy the build scripts")
            .mapIndexed { i, t -> Suggestion.Thread("t$i-thread", t, "thread:studio/t$i-thread", "Thread") }
        private val Paths = listOf(
            "sync/src/main/kotlin/SyncWorker.kt", "sync/src/main/kotlin/LaneQueue.kt", "sync/src/main/kotlin/QueueStore.kt",
            "src/upload/assemble.ts", "src/billing/topics.ts", "docs/webhooks.md", "src/billing/index.ts", "src/upload/index.ts",
        ).map { Suggestion.Path(it, false) } + Suggestion.Path("src/billing/", true)
    }
}
