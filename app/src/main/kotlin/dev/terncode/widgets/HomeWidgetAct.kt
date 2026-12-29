package dev.terncode.widgets

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import dev.terncode.calls.Answer
import dev.terncode.live.hashOf
import dev.terncode.live.order
import dev.terncode.shell.AppModel
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * A button of a widget was tapped: the app opens on the thread that made it, and what the button says is done where the
 * user sees it. Not exported, so that no other app can have words sent or tasks run.
 */
class HomeWidgetAct : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppModel.wanted()
        val words = intent.getStringExtra(WORDS)
        val environmentId = intent.getStringExtra(MACHINE)
        val threadId = intent.getStringExtra(THREAD)
        val isPrompt = intent.getBooleanExtra(PROMPT, false)
        if (savedInstanceState == null && words != null && environmentId != null) {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<Intent>(OPENS)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            if (isFirst(intent.dataString)) MainScope().launch { act(environmentId, threadId, isPrompt, words) }
        }
        finish()
    }

    /** A second tap while the app comes up is the same one. */
    private fun isFirst(what: String?): Boolean {
        val now = SystemClock.elapsedRealtime()
        val isNew = what != last || now - lastAt > TWICE_MILLIS
        last = what
        lastAt = now
        return isNew
    }

    internal companion object {
        private var last: String? = null
        private var lastAt = 0L
        private const val TWICE_MILLIS = 1_500L
        private const val START_MILLIS = 10_000L
        private const val WAIT_MILLIS = 15_000L
        private const val MACHINE = "machine"
        private const val THREAD = "thread"
        private const val WORDS = "words"
        private const val PROMPT = "prompt"
        private const val OPENS = "opens"

        fun intent(context: Context, widget: HomeWidget, act: WidgetAct): Intent {
            val words = when (act) {
                is WidgetAct.Prompt -> act.text
                is WidgetAct.RunTask -> act.id
                is WidgetAct.Web -> error("the browser's")
            }
            return Intent(Intent.ACTION_VIEW, Uri.Builder().scheme("tern-widget").opaquePart("${widget.key}/${act is WidgetAct.Prompt}/${hashOf(words)}").build(), context, HomeWidgetAct::class.java)
                .putExtra(MACHINE, widget.environmentId).putExtra(THREAD, widget.threadId).putExtra(WORDS, words).putExtra(PROMPT, act is WidgetAct.Prompt).putExtra(OPENS, HomeWidgetViews.opens(context, widget))
        }

        /**
         * Into the turn or after it, as the user set it for the composer (T3 `followUpBehavior`). Not `steer`, which is refused
         * while a turn only begins: with `auto` the machine steers where the agent takes it and queues where not, and no tap is lost.
         */
        internal fun JsonObjectBuilder.followUp(steers: Boolean) {
            if (steers) put("deliveryIntent", "auto")
            putJsonObject("dispatchMode") { put("type", if (steers) "start_immediately" else "queue_after_active") }
        }

        private suspend fun act(environmentId: String, threadId: String?, isPrompt: Boolean, words: String) {
            val backend = withContext(Dispatchers.IO) { AppModel.of(null, START_MILLIS) }?.phone?.backend ?: return
            val calls = backend.calls(environmentId)
            withTimeoutOrNull(WAIT_MILLIS) { calls.online.first { it } }
            if (!isPrompt) {
                backend.notice(
                    when (val answer = calls.ask("scheduledTasks.runNow", buildJsonObject { put("id", words) })) {
                        is Answer.Given -> "The task runs"
                        is Answer.Refused -> answer.words
                        Answer.None -> "${calls.name} did not answer: the task may not run"
                    },
                )
                return
            }
            if (threadId == null) return backend.notice("The thread of this widget is gone")
            calls.order("message.dispatch", threadId) {
                put("messageId", "message-${UUID.randomUUID()}")
                put("text", words)
                putJsonArray("attachments") { }
                followUp(backend.prefs.prefs.value.steers)
                put("createdBy", "user")
                put("creationSource", "mobile")
            }?.let(backend::notice)
        }
    }
}
