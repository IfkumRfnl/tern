package dev.terncode.live

import dev.terncode.calls.flag
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.feature.composer.model.ComposerAction
import dev.terncode.feature.composer.model.MentionHits
import dev.terncode.feature.composer.search.Suggestion
import dev.terncode.feature.composer.search.linkedFirst
import dev.terncode.feature.composer.search.pullMatches
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.search.InboxSearch
import dev.terncode.feature.pulls.AgentTasks
import dev.terncode.feature.pulls.Pull
import dev.terncode.feature.pulls.PullKey
import dev.terncode.feature.pulls.said
import dev.terncode.feature.inbox.search.SearchFilter
import dev.terncode.feature.inbox.search.ThreadResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/** Where a composer's `@` looks: a machine, the folder of its thread or project, and the thread that does not mention itself. */
internal data class MentionPlace(val environmentId: String, val folder: String, val threadId: String? = null, val projectId: String = "")

/**
 * Finds what an `@` word names, as T3's composer does: threads, other machines and projects here at once, files on the machine
 * when the word has stood still; and the pull requests of the project's repository for a `#` word. [tell] on any thread.
 */
internal class MentionDesk(private val backend: Backend, private val tell: (MentionHits?) -> Unit) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val engine = InboxSearch()
    private val links = MentionLinks(backend::calls)
    private var job: Job? = null

    /** The machine's own words for the pull requests last offered, by [Suggestion.Pull.key]: a pick makes its context record of them. */
    private val pullJson = ConcurrentHashMap<String, Pair<String, JsonElement>>()

    /** Main thread. A null [query] ends the search; with [pulls], the project's pull requests are looked for. */
    fun find(query: String?, place: MentionPlace?, pulls: Boolean = false) {
        job?.cancel()
        job = null
        if (query == null || place == null) return tell(null)
        if (pulls) {
            job = scope.launch {
                // The thread's own at once, as T3 offers them while it searches.
                val linked = linked(place)
                tell(MentionHits(query, pullsFor = query, pulls = linkedFirst(emptyList(), linked, query)))
                delay(PULL_WAIT_MILLIS)
                tell(pulls(query, place, linked))
            }
            return
        }
        job = scope.launch {
            val threads = threads(query, place)
            val paired = backend.inbox.state.value.environments.map { it.id to it.name }
            val (linked, fresh) = links.known(place.environmentId)
            var machines = MentionItems.machines(MentionLinks.all(paired, linked), place.environmentId, query)
            val projects = MentionItems.projects(backend.projectList.value, place.environmentId, query)
            tell(MentionHits(query, threads, machines = machines, projects = projects))
            if (!fresh && query.isNotBlank()) {
                machines = MentionItems.machines(MentionLinks.all(paired, links.ask(place.environmentId)), place.environmentId, query)
                tell(MentionHits(query, threads, machines = machines, projects = projects))
            }
            if (place.folder.isEmpty()) return@launch
            delay(WAIT_MILLIS)
            val paths = paths(query, place)
            if (paths.isNotEmpty()) tell(MentionHits(query, threads, paths, machines = machines, projects = projects))
        }
    }

    private fun threads(query: String, place: MentionPlace): List<Suggestion.Thread> {
        if (query.isBlank()) return emptyList()
        val found = synchronized(engine) { engine.results(backend.inbox.state.value, query, SearchFilter(environmentId = place.environmentId), System.currentTimeMillis()) }
        return found.filterIsInstance<ThreadResult>().filter { it.row.key.threadId != place.threadId && !it.fromMessages }.take(MOST_THREADS).map {
            Suggestion.Thread(it.row.key.threadId, it.row.title, ThreadLinks.mention(it.row.key, it.row.title), it.row.project.name)
        }
    }

    private suspend fun paths(query: String, place: MentionPlace): List<Suggestion.Path> {
        val answer = backend.calls(place.environmentId).ask("projects.searchEntries", buildJsonObject {
            put("cwd", place.folder)
            put("query", query.trim().take(MOST_QUERY))
            put("limit", MOST_PATHS)
        })
        return answer.value.list("entries").mapNotNull { e -> e.text("path")?.let { Suggestion.Path(it, e.text("kind") == "directory") } }
    }

    /** The thread's own pull requests, as its machine last said them. */
    private fun linked(place: MentionPlace): List<Suggestion.Pull> {
        val id = place.threadId ?: return emptyList()
        val links = backend.machine(place.environmentId)?.hub?.session(id)?.state?.data?.thread?.pullRequests ?: return emptyList()
        return runCatching { MentionItems.linked(links.parse()) }.getOrDefault(emptyList())
    }

    /** The project's repository as its machine names it: only its pull requests are offered (T3 `repositoryIdentity.displayName`). */
    private fun repository(place: MentionPlace): String? =
        RepositoryIdentity.of(backend.repositories[place.environmentId + "/" + place.projectId])?.displayName

    /** As T3's useComposerPullRequestSearch: all states, the first 200; a number is matched here, words are asked for. */
    private suspend fun pulls(query: String, place: MentionPlace, linked: List<Suggestion.Pull>): MentionHits {
        val repository = repository(place)
        if (place.projectId.isEmpty() || repository == null) return MentionHits(query, pullsFor = query, pulls = linkedFirst(emptyList(), linked, query))
        val numeric = query.all { it.isDigit() }
        val calls = backend.calls(place.environmentId)
        val answer = calls.ask("pullRequests.list", buildJsonObject {
            put("projectId", place.projectId)
            put("state", "all")
            put("limit", MOST_PULLS_ASKED)
            if (!numeric && query.isNotEmpty()) put("query", query.take(MOST_QUERY))
        }, PULL_MILLIS)
        val listed = answer.value.list("entries")
        // T3: a number the list does not hold is asked for by itself, so an old pull request is found too.
        val exact = if (numeric) PullExact.ask(calls, place.projectId, repository, query, listed) else null
        val found = (listOfNotNull(exact) + listed).filter { it.words("projectId").ifEmpty { place.projectId } == place.projectId }.map { e ->
            val p = Suggestion.Pull(
                e.int("number"), e.words("title"), e.words("url"), e.words("headBranch"), e.words("baseBranch"),
                e.words("state"), e.flag("isDraft"), e.words("host").ifEmpty { PullExact.host(e.words("url")) }, e.words("repository"), e.words("updatedAt"),
            )
            pullJson[p.key] = place.environmentId to e
            p
        }
        for (l in linked) if (pullJson[l.key] == null) pullJson[l.key] = place.environmentId to linkJson(l, place.projectId)
        val trouble = said(answer, calls.name) ?: answer.value.list("errors").firstNotNullOfOrNull { e -> e.words("message").ifEmpty { null } }
        return MentionHits(query, pullsFor = query, pulls = pullMatches(found, query, repository, linked), trouble = trouble)
    }

    /** A pick names its context record in the words, as T3's does; the record goes with the message only while they name it. */
    fun attach(pick: ComposerAction.Attach, at: ThreadKey) {
        pick.record?.let { return backend.contexts.add(at, ContextPiece(pick.id, it.text("label").orEmpty(), it, inline = true)) }
        val pull = pick.pull ?: return
        val (environmentId, json) = pullJson[pull.key] ?: return
        val p = Pull(PullKey(environmentId, json.words("projectId"), pull.host, pull.repository, pull.number), json)
        backend.contexts.add(at, ContextPiece(pick.id, "#${pull.number}", AgentTasks.context(p, pick.id), inline = true))
    }

    /** A linked pull request in the words of `pullRequests.list`, for its context record. */
    private fun linkJson(l: Suggestion.Pull, projectId: String): JsonElement = buildJsonObject {
        put("projectId", projectId)
        put("number", l.number)
        put("title", l.title)
        put("url", l.url)
        put("headBranch", l.head)
        put("baseBranch", l.base)
        put("state", l.state)
        put("isDraft", l.isDraft)
    }

    override fun close() = scope.cancel()

    private companion object {
        const val WAIT_MILLIS = 200L
        const val MOST_THREADS = 5
        const val MOST_PATHS = 20
        const val MOST_QUERY = 256
        const val PULL_WAIT_MILLIS = 180L
        const val PULL_MILLIS = 30_000L
        const val MOST_PULLS_ASKED = 200
    }
}
