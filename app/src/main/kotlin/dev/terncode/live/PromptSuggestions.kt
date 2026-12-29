// Which suggested prompt is offered, and when, is ported from T3 Code packages/client-runtime/src/state/threadActivityAnnouncement.ts
// (offeredPromptSuggestion) and apps/mobile/src/state/use-thread-composer-state.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.Told
import dev.terncode.calls.text
import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.protocol.model.Run
import dev.terncode.protocol.model.RunStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the machine thinks the user may ask next in one thread. [changed] on any thread. */
internal class PromptSuggestions(private val backend: Backend, private val key: ThreadKey, private val changed: () -> Unit) : AutoCloseable {
    class Said(val runId: String, val text: String)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    @Volatile
    var said: Said? = null
        private set

    /** Listens while [on]; the same word again does nothing. Any thread. */
    @Synchronized
    fun listen(on: Boolean) {
        if (on == (job != null)) return
        job?.cancel()
        job = null
        if (!on) return clear()
        job = scope.launch {
            backend.calls(key.environmentId).follow("orchestration.subscribePromptSuggestion", buildJsonObject { put("threadId", key.threadId) }).collect { told ->
                if (told !is Told.Value) return@collect
                val run = told.value.text("runId")
                val words = told.value.text("text")?.trim().orEmpty()
                said = if (run != null && words.isNotEmpty()) Said(run, words) else null
                changed()
            }
        }
    }

    private fun clear() {
        if (said == null) return
        said = null
        changed()
    }

    override fun close() = scope.cancel()

    companion object {
        /** An older machine does not have the setting, nor the question. */
        fun isOn(catalog: ServerCatalog): Boolean = (catalog.setting("promptSuggestionsEnabled") as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true

        /**
         * [said] while its run is the last that ran, and is completed. A steer leaves a cancelled run that never started as the
         * last one, a rewind leaves rolled-back ones: both are passed over. [latestRunId] is the row's last run, which the thread
         * may not have heard of yet: then nothing is offered.
         */
        fun offered(said: Said?, runs: List<Run>, latestRunId: String?): String? {
            if (said == null || latestRunId != null && runs.none { it.id == latestRunId }) return null
            val last = runs.lastOrNull { it.status != RunStatus.RolledBack && !(it.status == RunStatus.Cancelled && it.startedAt == null) }
            return said.text.takeIf { last?.id == said.runId && last.status == RunStatus.Completed }
        }
    }
}
