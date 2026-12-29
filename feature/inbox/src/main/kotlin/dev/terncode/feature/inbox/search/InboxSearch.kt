// The limits and the order of the groups follow T3 Code 58a4e59 (MIT, see NOTICE):
// apps/mobile/src/features/keyboard/commandPaletteItems.ts. Where a message match leads follows searchThreadList and
// insertLead (packages/client-runtime/src/state, bd8b92385). Without a query it lists what the prototype lists.
package dev.terncode.feature.inbox.search

import androidx.compose.runtime.Immutable
import dev.terncode.feature.inbox.PastedLink
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.InboxState
import dev.terncode.feature.inbox.model.RowProject

/** What the field accepts besides threads and projects. */
enum class SearchCommand(val title: String, internal val keywords: List<String>) {
    Usage("Usage", listOf("limits", "cost", "tokens")),
    Settings("Settings", listOf("preferences")),
    Environments("Environments", listOf("machines", "connect")),
    Appearance("Appearance", listOf("theme", "dark", "light", "text size")),
    NewThread("New thread", listOf("start", "create")),
    Projects("Projects", listOf("folder", "repository")),
    AddProject("Add a project", listOf("clone", "folder", "repository", "new project")),
    Triage("Triage a problem with T3", listOf("bug", "report", "issue", "help")),
    Archive("Archive", emptyList()),
    ScheduledTasks("Scheduled tasks", listOf("cron")),
    PullRequests("Pull requests", listOf("pr", "review")),
    HiddenModels("Hidden models", listOf("model")),
}

@Immutable
sealed interface SearchResult {
    val key: String
    val ranges: List<SearchRange>
}

/** [hint] stands in for the second line when the title shows no match. */
@Immutable
data class ThreadResult(
    val row: InboxRow,
    override val ranges: List<SearchRange> = emptyList(),
    val hint: MatchHint? = null,
    val fromMessages: Boolean = false,
    val snippet: String = "",
    /** The message the snippet is from; older servers do not say. */
    val messageId: String? = null,
    /** Where the snippet has the words searched for, and whether the user wrote it. */
    val snippetRanges: List<SearchRange> = emptyList(),
    val byUser: Boolean = false,
    /** Only its project's or machine's name matched. */
    val byName: Boolean = false,
) : SearchResult {
    override val key: String get() = row.key.text
}

/** What the screen under the palette offers (T3's thread actions); [icon] is drawn in front. */
class HostAction(val key: String, val title: String, val keywords: List<String>, val icon: dev.terncode.design.icons.IconShape, val run: () -> Unit)

@Immutable
data class ActionResult(val action: HostAction, override val ranges: List<SearchRange> = emptyList()) : SearchResult {
    override val key: String get() = "action:${action.key}"
}

@Immutable
data class CommandResult(val command: SearchCommand, override val ranges: List<SearchRange>) : SearchResult {
    override val key: String get() = command.name
}

@Immutable
data class ProjectResult(val project: RowProject, override val ranges: List<SearchRange>) : SearchResult {
    override val key: String get() = "project:${project.environmentId}:${project.id}"
}

/** The typed text is a link the app knows: it comes first. */
@Immutable
data class LinkResult(val text: String, val link: PastedLink) : SearchResult {
    override val key: String get() = "pasted"
    override val ranges: List<SearchRange> get() = emptyList()
}

/** A chip above the field: one machine or one project. */
@Immutable
data class SearchFilter(val environmentId: String? = null, val projectId: String? = null) {
    fun holds(row: InboxRow): Boolean =
        (environmentId == null || row.key.environmentId == environmentId) && (projectId == null || row.project.id == projectId)
}

/**
 * Local search. One instance per thread that searches: it keeps the folded fields of the rows it has seen. Rows that
 * kept their object keep their fields.
 */
class InboxSearch {
    private class Entry(val row: InboxRow, val label: String?, val subject: ThreadSubject)
    private class Named<T>(val of: T, val fields: TermFields)

    private var state: InboxState? = null
    private var entries: List<Entry> = emptyList()
    private var projects: List<Named<RowProject>> = emptyList()
    private val commands = SearchCommand.entries.map { Named(it, TermFields(it.title, it.keywords)) }

    private var actions: List<Named<HostAction>> = emptyList()

    /** Best first. [offered]: the actions of the screen under the palette. `>` first lists only actions (T3 `actionsOnly`). */
    fun results(state: InboxState, query: String, filter: SearchFilter?, now: Long, offered: List<HostAction> = emptyList()): List<SearchResult> {
        if (actions.map { it.of } != offered) actions = offered.map { Named(it, TermFields(it.title, it.keywords)) }
        val actionsOnly = query.startsWith(">")
        val folded = foldSearchQuery(if (actionsOnly) query.drop(1) else query)
        if (actionsOnly) {
            if (folded.isEmpty()) return offered.map { ActionResult(it) } + SearchCommand.entries.map { CommandResult(it, emptyList()) }
            val words = Query(folded)
            return rankGroups(listOf(RankGroup(actions + commands) { c, typos -> c.fields.score(words, typos) })).flatMap { (_, items) -> items.map { result(it) } }
        }
        if (folded.isEmpty()) return offered.map { ActionResult(it) } + latest(state, filter)
        use(state)
        val q = ThreadQuery(folded)
        val words = Query(folded)
        val shown = if (filter == null) entries else entries.filter { filter.holds(it.row) }
        val threads = RankGroup(shown) { e, typos -> scoreThread(q, e.subject, now, typos) }
        val groups: List<RankGroup<*, *>> = if (filter != null) {
            listOf(threads)
        } else {
            listOf(
                RankGroup(actions + commands) { c, typos -> c.fields.score(words, typos) },
                threads,
                RankGroup(projects) { p, typos -> p.fields.score(words, typos) },
            )
        }
        val ranked = rankGroups(groups)
        val threadsMatch = ranked.any { it.first === threads }
        val out = ArrayList<SearchResult>()
        for ((group, items) in ranked) {
            val limit = if (group === threads) THREAD_LIMIT else if (threadsMatch) SECONDARY_LIMIT else items.size
            items.take(limit).mapTo(out) { result(it) }
        }
        val hits = messageHits(state, query, filter, out, now)
        // One whose messages hold the words says more than a thread of a project of that name.
        val lead = hits.firstOrNull()?.takeIf { it.leads } ?: return out + hits.map { it.result }
        val at = out.indexOfFirst { it is ThreadResult && it.byName }
        if (at < 0) return out + hits.map { it.result }
        out.add(at, lead.result)
        return out + hits.drop(1).map { it.result }
    }

    private fun result(r: RankedItem<*, *>): SearchResult = when (val item = r.item) {
        is Entry -> ThreadResult(item.row, r.match.ranges, (r.match as ThreadMatch).hint(), byName = r.match.contextOnly)
        is Named<*> -> when (val of = item.of) {
            is SearchCommand -> CommandResult(of, r.match.ranges)
            is HostAction -> ActionResult(of, r.match.ranges)
            else -> ProjectResult(of as RowProject, r.match.ranges)
        }
        else -> error("unknown item")
    }

    /** They come after the local results; those hold their places. */
    private fun messageHits(state: InboxState, query: String, filter: SearchFilter?, listed: List<SearchResult>, now: Long): List<MessageRanks.Ranked> {
        val hits = state.messageHits?.takeIf { it.query == query.trim() } ?: return emptyList()
        val seen = listed.mapTo(HashSet()) { it.key }
        val rows = entries.associateBy { it.row.key }
        val found = hits.threads.mapNotNull { hit ->
            val row = (rows[hit.key]?.row ?: hit.row)?.takeIf { seen.add(it.key.text) && (filter == null || filter.holds(it)) } ?: return@mapNotNull null
            MessageRanks.Ranked(
                ThreadResult(row, fromMessages = hit.snippet.isNotEmpty() || hit.row == null, snippet = hit.snippet, messageId = hit.messageId, snippetRanges = SnippetMarks.of(hit.snippet, hits.query), byUser = hit.rank.byUser),
                hit.rank, usageBoost(rows[hit.key]?.subject ?: subject(row, null), now),
            )
        }
        return ranks.order(hits.query, found, now)
    }

    private val ranks = MessageRanks()

    private fun use(state: InboxState) {
        if (this.state === state) return
        val old = entries.associateBy { it.row.key }
        val names = if (state.environments.size < 2) emptyMap() else state.environments.associate { it.id to it.name }
        entries = state.sections.flatMap { s ->
            s.rows.map { row ->
                val label = names[row.key.environmentId]
                old[row.key]?.takeIf { it.row === row && it.label == label } ?: Entry(row, label, subject(row, label))
            }
        }
        if (this.state?.projects !== state.projects) projects = state.projects.map { Named(it, TermFields(it.name, emptyList())) }
        this.state = state
    }

    private fun subject(row: InboxRow, label: String?) = ThreadSubject(
        id = row.key.threadId,
        title = row.title,
        branch = row.marks.branch,
        projectTitle = row.project.name,
        environmentLabel = label,
        pulls = row.marks.pull?.let { listOf(SubjectPull(it.number, it.title)) }.orEmpty(),
        issue = row.marks.issue,
        activityAt = row.time.activityAt,
        opens = row.marks.opens,
    )

    companion object {
        private const val THREAD_LIMIT = 20

        /** Next to matching threads, other groups show only their best few rows. */
        private const val SECONDARY_LIMIT = 3
        private const val LATEST = 9

        /** Without a query: the first rows of the inbox. Cheap enough for the frame that opens the search. */
        fun latest(state: InboxState, filter: SearchFilter?): List<SearchResult> = state.sections.asSequence()
            .flatMap { it.rows }
            .filter { filter == null || filter.holds(it) }
            .take(LATEST)
            .map { ThreadResult(it) }
            .toList()
    }
}
