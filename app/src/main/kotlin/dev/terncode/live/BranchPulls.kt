// How often a state is asked for follows T3 Code packages/client-runtime/src/state/pullRequests.ts (summary) and
// apps/mobile/src/features/threads/thread-list-v2-items.tsx at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RowPull
import dev.terncode.feature.inbox.sync.PullRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A pull request the list shows and of which the machine told only the number. */
internal data class WantedPull(val environmentId: String, val ref: PullRef, val settled: Boolean)

/**
 * The real state of pull requests that are known by their branch alone. Each is asked for once, however many rows show it,
 * a few at a time and only while somebody looks; scrolling asks for nothing.
 */
internal class BranchPulls(private val backend: Backend, private val scope: CoroutineScope, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Seen(val next: Long)

    private val seen = LinkedHashMap<WantedPull, Seen>()

    fun follow() {
        scope.launch {
            while (true) {
                backend.inFront.first { it }
                val wanted = backend.inbox.wantedPulls.value
                val due = wanted.filter { w -> (seen[w]?.next ?: 0) <= now() && backend.calls(w.environmentId).online.value }
                for (few in due.chunked(AT_ONCE)) {
                    if (!backend.inFront.value) break
                    coroutineScope { few.map { w -> async { w to ask(w) } }.awaitAll() }.groupBy({ it.first.environmentId }, { it.first.ref to it.second }).forEach { (id, found) ->
                        backend.inbox.pulls(id, found.mapNotNull { (ref, pull) -> pull?.let { ref to it } }.toMap())
                    }
                }
                while (seen.size > MOST) seen.remove(seen.keys.first())
                withTimeoutOrNull(FRESH) { backend.inbox.wantedPulls.first { it != wanted } }
            }
        }
    }

    private suspend fun ask(w: WantedPull): RowPull? {
        val json = backend.calls(w.environmentId).ask("pullRequests.summary", buildJsonObject {
            put("projectId", w.ref.projectId)
            put("repository", w.ref.repository)
            put("number", w.ref.number)
        }).value
        val state = when (json.text("state")) {
            "merged" -> PullState.Merged
            "closed" -> PullState.Closed
            "open" -> if (json.flag("isDraft")) PullState.Draft else PullState.Open
            else -> null
        }
        val wait = when (state) {
            null -> AFTER_NO
            PullState.Merged -> NEVER
            else -> if (w.settled) FRESH_SETTLED else FRESH
        }
        seen.remove(w)
        seen[w] = Seen(if (wait == NEVER) NEVER else now() + wait)
        return state?.let { RowPull(w.ref.number, it, json.words("title")) }
    }

    private companion object {
        const val AT_ONCE = 4
        const val MOST = 500
        const val FRESH = 60_000L
        const val FRESH_SETTLED = 600_000L
        const val AFTER_NO = 300_000L
        const val NEVER = Long.MAX_VALUE
    }
}
