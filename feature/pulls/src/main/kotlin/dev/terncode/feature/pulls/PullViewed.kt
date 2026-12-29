// Which files the viewer marked as seen at the host, after T3 Code apps/mobile/src/features/pull-requests/
// (the marks are read again when the pull request's head moves) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The marks of one pull request. Main thread. */
@Stable
class PullViewed internal constructor(private val model: PullModel, private val scope: CoroutineScope) {
    val marks = mutableStateMapOf<String, Boolean>()

    /** The head the marks were read at; null until they were asked for. */
    private var at: String? = null
    private var reading: Job? = null

    /** Marks that are on their way: an answer from before them does not take them back. */
    private val sending = HashMap<String, Int>()

    fun read(head: String?) {
        at = head.orEmpty()
        reading?.cancel()
        reading = scope.launch {
            val json = model.ask("pullRequests.filesViewed").value ?: return@launch
            take(json.list("files").associate { it.words("path") to (it.text("state") == "viewed") })
        }
    }

    /** The host takes a mark back from a file that changed since: one kept from the old head would hide what is new. */
    fun moved(head: String?) {
        if (at != null && head != null && head != at) read(head)
    }

    internal fun take(now: Map<String, Boolean>) {
        marks.keys.filter { it !in now && it !in sending }.forEach { marks.remove(it) }
        for ((path, on) in now) if (path !in sending) marks[path] = on
    }

    fun mark(path: String, on: Boolean) {
        marks[path] = on
        sending[path] = (sending[path] ?: 0) + 1
        scope.launch {
            val answer = model.ask("pullRequests.setFilesViewed") {
                put("files", JsonArray(listOf(buildJsonObject {
                    put("path", path)
                    put("viewed", on)
                })))
            }
            val left = (sending[path] ?: 1) - 1
            if (left == 0) sending.remove(path) else sending[path] = left
            said(answer, model.calls.name)?.let {
                if (left == 0) marks[path] = !on
                model.tell(it)
            }
        }
    }
}
