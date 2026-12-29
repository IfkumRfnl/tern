package dev.terncode.feature.inbox.bar

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import dev.terncode.feature.inbox.InboxHost
import dev.terncode.feature.inbox.list.InboxListState
import dev.terncode.feature.inbox.model.InboxAction
import dev.terncode.feature.inbox.model.InboxSource
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.search.ActionResult
import dev.terncode.feature.inbox.search.HostAction
import dev.terncode.feature.inbox.search.InboxSearch
import dev.terncode.feature.inbox.search.LinkResult
import dev.terncode.feature.inbox.search.SearchFilter
import dev.terncode.feature.inbox.search.SearchHistory
import dev.terncode.feature.inbox.search.SearchResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** The results on screen and the query they belong to. */
internal class Found(val query: String, val results: List<SearchResult>)

/**
 * The search of the command bar. Opening lists the latest rows in the same frame; typing ranks on one background
 * thread, which keeps what it has folded, so a keystroke's results are there a frame later.
 */
@Stable
internal class SearchState(private val list: InboxListState, private val source: InboxSource, private val host: InboxHost) {
    val typed = TextFieldState()
    var open by mutableStateOf(false)
        private set
    var filter by mutableStateOf<SearchFilter?>(null)
        private set
    var found by mutableStateOf(Found("", emptyList()))
        private set

    /** The last searches, shown while nothing is typed. */
    var recent by mutableStateOf(emptyList<String>())
        private set

    /** Where the bench build reports how long a keystroke took. */
    var onFound: (query: String) -> Unit = {}

    private val engine = InboxSearch()

    /** What the screen under the palette offers; read when the search opens. */
    private var actions: List<HostAction> = emptyList()
    private val ranking: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val query: String get() = typed.text.toString()

    fun start() {
        if (open) return
        filter = null
        recent = host.recentSearches
        actions = host.actions()
        found = Found("", actions.map { ActionResult(it) } + InboxSearch.latest(list.state, null))
        open = true
    }

    /** The Go key: opens the best match of what is typed, also when its results are not there yet. */
    fun go(pick: (SearchResult) -> Unit) {
        when {
            query.isBlank() -> return
            found.query == query -> found.results.firstOrNull()?.let(pick)
            else -> waiting = pick
        }
    }

    private var waiting: ((SearchResult) -> Unit)? = null

    /** Remembers what was typed, as T3 does when its search closes, is submitted or picks. */
    fun close() {
        remember(query)
        open = false
        waiting = null
        typed.clearText()
    }

    /** A recent search typed again. */
    fun reuse(query: String) = typed.setTextAndPlaceCursorAtEnd(query)

    fun clearHistory() {
        recent = emptyList()
        host.keepSearches(recent)
    }

    private fun remember(query: String) {
        val next = SearchHistory.remember(host.recentSearches, query)
        if (next != host.recentSearches) host.keepSearches(next)
    }

    fun toggle(next: SearchFilter) {
        filter = if (filter == next) null else next
    }

    /** Runs while the search is open. */
    suspend fun run() {
        val warm = list.state
        withContext(ranking) { engine.results(warm, "warm up", null, System.currentTimeMillis()) }
        snapshotFlow { Ask(query, filter, list.state) }.collectLatest { ask ->
            found = if (ask.query.isBlank()) {
                Found("", actions.map { ActionResult(it) } + InboxSearch.latest(ask.state, ask.filter))
            } else {
                val link = host.pasted(ask.query)?.takeIf { !ask.query.startsWith(">") }?.let { LinkResult(ask.query.trim(), it) }
                Found(ask.query, listOfNotNull(link) + withContext(ranking) { engine.results(ask.state, ask.query, ask.filter, System.currentTimeMillis(), actions) })
            }
            onFound(ask.query)
            val go = waiting
            waiting = null
            if (go != null) found.results.firstOrNull()?.let(go)
        }
    }

    /** Asks the machines once the query has stood still. */
    suspend fun askMachines() = snapshotFlow { query.trim() }.collectLatest { q ->
        delay(SERVER_WAIT_MS)
        if (q.length > 2 && !q.startsWith(">")) source.dispatch(InboxAction.SearchMessages(q))
    }

    private class Ask(val query: String, val filter: SearchFilter?, val state: InboxState) {
        override fun equals(other: Any?) = other is Ask && query == other.query && filter == other.filter && state === other.state
        override fun hashCode() = query.hashCode()
    }

    private companion object {
        const val SERVER_WAIT_MS = 350L
    }
}
