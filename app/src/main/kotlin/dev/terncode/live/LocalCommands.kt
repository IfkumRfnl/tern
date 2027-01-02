// T3's own composer commands, from T3 Code at 678a906e (MIT, see NOTICE): `/clear` as in packages/shared/src/composerTrigger.ts
// (isClearComposerCommand), apps/mobile/src/features/threads/ThreadDetailScreen.tsx (freshSessionAvailable),
// use-composer-command-menu.ts and apps/mobile/src/state/use-thread-composer-state.ts; Codex `/feedback` as in
// use-thread-composer-state.ts and packages/client-runtime/src/state/threadFeedback.ts (parseCodexFeedbackCommand, codexFeedbackNotice).
package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.feature.composer.model.CommandDoes
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SlashCommand
import dev.terncode.feature.inbox.model.ThreadKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Commands the phone does itself instead of sending them to the agent as words. */
internal object LocalCommands {
    val Clear = SlashCommand("clear", "Start a fresh session", does = CommandDoes.FreshSession)
    private val CLEAR = Regex("/clear\\s*", RegexOption.IGNORE_CASE)
    private val FEEDBACK = Regex("/feedback(?:\\s+([\\s\\S]*))?", RegexOption.IGNORE_CASE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private const val CODEX = "codex"

    /** T3 `freshSessionAvailable`: the machine can start a session afresh, the thread has run, and nothing it asks owns the composer. */
    fun freshOffered(backend: Backend, environmentId: String, hasRuns: Boolean, asks: Boolean): Boolean =
        hasRuns && !asks && backend.calls(environmentId).config.value.at("environment", "capabilities").flag("freshContext")

    /** Where `/clear` is offered, T3's own stands in for the provider's, which would clear a session T3 still treats as live. */
    fun commands(provider: List<SlashCommand>, fresh: Boolean): List<SlashCommand> =
        if (fresh) listOf(Clear) + provider.filter { it.name != Clear.name } else provider

    fun captainOffered(backend: Backend, key: ThreadKey): Boolean =
        CaptainOrders.isOn(backend.calls(key.environmentId)) && backend.inbox.shell(key)?.let(CaptainOrders::canBecome) == true

    private val promoting: MutableSet<ThreadKey> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Makes the thread a captain. `/captain` with more: [send] gets what is left of [message]. Until the thread is one, the words are on
     * the disk, and they are back in the field as they were when it did not become one.
     */
    fun promote(backend: Backend, key: ThreadKey, message: OutgoingMessage? = null, send: (OutgoingMessage) -> Unit = {}) {
        val kept = message?.let { KeptWord("captain-${it.id}", key, Drafts.key(key.environmentId, key.threadId), it.draft, WordsFrom.Unsent) }
        scope.launch {
            kept?.let { backend.words.put(it) }
            val became = promoting.add(key) && try {
                backend.makeCaptain(key)
            } finally {
                promoting -= key
            }
            if (!became) return@launch kept?.let { backend.words.ready(it.messageId) } ?: Unit
            if (message != null) send(message.copy(draft = message.draft.copy(text = CaptainOrders.promptOf(message.text).orEmpty())))
            kept?.let { backend.words.drop(it.messageId) }
        }
    }

    fun isClear(text: String): Boolean = CLEAR.matches(text.trim())

    /** The reason of `/feedback [reason]`, empty without one; null for any other text. */
    fun feedback(text: String): String? = FEEDBACK.matchEntire(text.trim())?.groupValues?.get(1)?.trim()

    /**
     * True when [message] was done here and is not to be sent: `/clear` alone, where offered, [arm]s a fresh session; Codex's
     * `/feedback [reason]` goes to OpenAI. Neither takes files; `/clear` takes no context either (T3 use-thread-composer-state.ts).
     */
    fun take(backend: Backend, key: ThreadKey, message: OutgoingMessage, freshOffered: Boolean, driver: String?, arm: () -> Unit): Boolean {
        CaptainOrders.promptOf(message.text)?.let { if (it.isEmpty() && message.attachments.isEmpty() && captainOffered(backend, key)) return true.also { promote(backend, key) } }
        if (message.attachments.isNotEmpty()) return false
        if (freshOffered && isClear(message.text) && backend.contexts.chips(key).isEmpty()) return true.also { arm() }
        val reason = (if (driver == CODEX) feedback(message.text) else null) ?: return false
        uploadFeedback(backend, key.environmentId, key.threadId, reason, backend.inbox.shell(key)?.activeProviderThreadId)
        return true
    }

    /** T3 `provider.uploadFeedback` for a Codex thread; [providerThread] null: the provider has no thread yet. */
    fun uploadFeedback(backend: Backend, environmentId: String, threadId: String, reason: String, providerThread: String?) {
        if (providerThread == null) return backend.notice("Start a Codex thread first: send a message before you submit feedback")
        backend.notice("Sending feedback to OpenAI…")
        val calls = backend.calls(environmentId)
        scope.launch {
            val answer = calls.ask("provider.uploadFeedback", buildJsonObject {
                put("threadId", threadId)
                if (reason.isNotEmpty()) put("reason", reason)
            })
            val id = (answer as? Answer.Given)?.value?.text("feedbackId")
            backend.notice(if (id != null) "Feedback sent to OpenAI. Thread ID: $id" else "Could not send feedback to OpenAI: ${answer.trouble(calls.name) ?: "no feedback ID came back"}")
        }
    }
}
