package dev.terncode.live

import dev.terncode.feature.composer.model.AnswerState
import dev.terncode.feature.composer.model.PendingRequest
import dev.terncode.feature.composer.model.QuestionsRequest
import dev.terncode.feature.composer.model.RequestAnswer
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.outbox.OutboxItem

/**
 * The answers a thread's composer gives to what the agent asks. [live] is what the thread asks while it is live, null when it is
 * not; [change] runs under the composer's lock and shows the result; [settled] takes the outbox after an answer went into it.
 */
internal class ComposerAnswers(
    private val backend: Backend,
    private val key: ThreadKey,
    private val live: () -> List<PendingRequest>?,
    private val change: (() -> Unit) -> Unit,
    private val settled: (List<OutboxItem>) -> Unit,
) {
    /** What the user has just answered, by request: until the outbox has it, or it is certain that it has not. Under the lock. */
    val taps = HashMap<String, AnswerState>()

    /** In the state when it returns. It goes out only if the thread, live, still asks the very same; either way that is said. */
    fun answer(seen: PendingRequest, given: RequestAnswer) {
        QuestionFiles.notReady(given)?.let { return backend.notice(it) }
        val answer = if (seen is QuestionsRequest) QuestionFiles.setAside(backend, key, seen, given) ?: return else given
        change { taps[seen.id] = AnswerState.Sending }
        val env = key.environmentId
        backend.on(env, { notSent(seen, "The machine is not there") }) { machine ->
            val asked = live()
            val now = asked?.firstOrNull { it.id == seen.id }
            when {
                !machine.isOnline || asked == null -> notSent(seen, "Not sent: ${backend.inbox.environment(env)?.name ?: "the machine"} is not there")
                now == null -> notSent(seen, "That request is over")
                now.asked != seen.asked -> notSent(seen, "The request has changed")
                giveAnswer(machine, key.threadId, seen.id, answer, backend::notice) == Given.Failed -> notSent(seen, null)
                else -> {
                    QuestionFiles.given(backend, key, seen.id, answer)
                    val all = SentCommands.read(machine.commands(key.threadId))
                    change {
                        taps -= seen.id
                        settled(all)
                    }
                }
            }
        }
    }

    private fun notSent(seen: PendingRequest, words: String?) {
        change { taps[seen.id] = AnswerState.NotSent }
        words?.let(backend::notice)
    }
}
