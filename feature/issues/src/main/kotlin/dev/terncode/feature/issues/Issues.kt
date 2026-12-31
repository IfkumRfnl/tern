package dev.terncode.feature.issues

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Loaded
import dev.terncode.design.page.here
import dev.terncode.feature.prose.ProseText
import dev.terncode.feature.pulls.PendingReactions
import dev.terncode.feature.pulls.Pick
import dev.terncode.feature.pulls.Picker
import dev.terncode.feature.pulls.Picks
import dev.terncode.feature.pulls.PullCopies
import dev.terncode.feature.pulls.PullText
import dev.terncode.feature.pulls.Reaction
import dev.terncode.feature.pulls.STILL
import dev.terncode.feature.pulls.Unsent
import dev.terncode.feature.pulls.WorkRun
import dev.terncode.feature.pulls.WritesTo
import dev.terncode.feature.pulls.instantOf
import dev.terncode.feature.pulls.reactionsOf
import dev.terncode.feature.pulls.runsAbout
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Where issues live: a project's place in a tracker. */
@Immutable
data class IssueScope(val environmentId: String, val projectId: String, val tracker: String, val host: String, val scope: String) {
    fun put(to: JsonObjectBuilder) {
        to.put("projectId", projectId)
        to.put("tracker", tracker)
        if (host.isNotEmpty()) to.put("host", host)
        to.put("scope", scope)
    }
}

/** One issue on one machine. */
@Immutable
data class IssueKey(val scope: IssueScope, val key: String) {
    val environmentId: String get() = scope.environmentId

    /** The same one, whatever machine says it. */
    val everywhere: String get() = "${scope.tracker}/${scope.host}/${scope.scope}#$key"

    fun payload(more: JsonObjectBuilder.() -> Unit = {}): JsonObject = buildJsonObject {
        scope.put(this)
        put("key", key)
        more()
    }

    fun args(): Array<String> = arrayOf(scope.environmentId, scope.projectId, scope.tracker, scope.host, scope.scope, key)

    companion object {
        fun of(args: List<String>): IssueKey? = if (args.size < 6) null else IssueKey(IssueScope(args[0], args[1], args[2], args[3], args[4]), args[5])
    }
}

@Immutable
data class Label(val name: String, val color: String)

@Immutable
data class Person(val login: String, val name: String) {
    val shown: String get() = name.ifEmpty { login }
}

@Immutable
data class IssueRow(
    val key: IssueKey, val displayKey: String, val title: String, val url: String, val author: String, val state: String, val isOpen: Boolean, val updatedAt: String, val createdAt: String,
    val assignees: List<Person>, val labels: List<Label>, val comments: Int, val project: String,
)

@Immutable
data class IssueComment(val id: String, val author: String, val body: ProseText, val at: String, val isInternal: Boolean, val reactions: List<Reaction>, val url: String)

@Immutable
data class IssueEvent(val id: String, val words: String, val at: String)

@Immutable
data class LinkedPull(val repository: String, val number: Int, val title: String, val url: String, val state: String, val closes: Boolean)

/** [states]: what it can be moved to. [may]: what this user may do at the tracker; [mayWrite]: this phone's session may change it at all. */
@Immutable
data class Issue(
    val row: IssueRow, val body: ProseText, val raw: String, val reactions: List<Reaction>, val comments: List<IssueComment>, val cursor: String?, val events: List<IssueEvent>, val pulls: List<LinkedPull>,
    val states: List<Pair<String, Boolean>>, val may: JsonElement?, val can: JsonElement?, val hasAudiences: Boolean, val lacksComments: Boolean = false, val mayWrite: Boolean = true,
) {
    fun may(what: String) = mayWrite && may.flag(what)
    fun can(what: String) = can.flag(what)
    val canReact: Boolean get() = mayWrite && can("reactions")
}

internal fun person(e: JsonElement?) = Person(e.words("login"), e.words("name"))

internal fun rowOf(environmentId: String, e: JsonElement): IssueRow {
    val scope = IssueScope(environmentId, e.words("projectId"), e.words("tracker"), e.words("host"), e.words("scope"))
    return IssueRow(
        IssueKey(scope, e.words("key")), e.words("displayKey"), e.words("title"), e.words("url"), e["author"].words("login"), e["state"].words("name"), e["state"].text("category") == "open", e.words("updatedAt"), e.words("createdAt"),
        e.list("assignees").map(::person), e.list("labels").map { Label(it.words("name"), it.words("color")) }, e.int("commentCount"), e.words("projectTitle"),
    )
}

/** With GitHub's HTML as the markdown that says the same, as a pull request's. */
private fun textOf(body: String): ProseText = ProseText.of(PullText.markdown(body))

internal fun commentOf(c: JsonElement) = IssueComment(c.words("id"), c["author"].words("login").ifEmpty { "Somebody" }, textOf(c.words("body")), c.words("createdAt"), c.flag("internal"), reactionsOf(c), c.words("url"))

internal fun issueOf(environmentId: String, e: JsonElement, mayWrite: Boolean = true) = Issue(
    rowOf(environmentId, e), textOf(e.words("body")), e.words("body"), reactionsOf(e), e.list("comments").map(::commentOf), e.text("commentsCursor"),
    e.list("events").map { v -> IssueEvent(v.words("id"), eventWords(v), v.words("createdAt")) },
    e.list("linkedPullRequests").map { p -> LinkedPull(p.words("repository"), p.int("number"), p.words("title"), p.words("url"), if (p.flag("isDraft")) "draft" else p.words("state"), p.flag("closesIssue")) },
    e.list("states").map { it.words("name") to (it.text("category") == "open") }, e["viewerPermissions"].takeIf { e.flag("writable") }, e["capabilities"], e.flag("commentAudiences"), e.flag("commentsUnavailable"), mayWrite,
)

internal fun eventWords(v: JsonElement): String {
    val who = v["actor"].words("login").ifEmpty { "Somebody" }
    val what = v.words("detail")
    return when (v.text("kind")) {
        "closed" -> "$who closed it" + if (what.isEmpty()) "" else " as $what"
        "reopened" -> "$who opened it again"
        "labeled" -> "$who added $what"
        "unlabeled" -> "$who removed $what"
        "assigned" -> "$who assigned $what"
        "unassigned" -> "$who unassigned $what"
        "renamed" -> "$who renamed it: $what"
        "state-changed" -> "$who moved it to $what"
        "referenced" -> "$who mentioned it in ${v.at("reference").let { r -> if (r == null) what else "${r.words("repository")}#${r.int("number")}" }}"
        else -> "$who: $what"
    }
}

/** What the list is narrowed to. */
@Immutable
data class IssueFilter(val state: String = "open", val involvement: String = "all", val sort: String = "updated", val labels: List<String> = emptyList(), val assignee: Person? = null, val project: Pair<String, String>? = null, val projectName: String = "") {
    fun payload(query: String, cursors: JsonObject?, fresh: Boolean): JsonObject = buildJsonObject {
        put("state", state)
        if (involvement != "all") put("involvement", involvement)
        put("sort", sort)
        put("limit", 50)
        project?.let { put("projectId", it.second) }
        if (labels.isNotEmpty()) put("labels", JsonArray(labels.map { JsonPrimitive(it) }))
        assignee?.let { put("assignee", it.login) }
        if (query.isNotBlank()) put("query", query.trim().take(200))
        cursors?.let { put("cursors", it) }
        if (fresh) put("refresh", true)
    }

    /** One line, for a saved view; [of] reads it. Whose it is does not come along: a person is of one tracker. */
    fun line(): String = buildJsonObject {
        put("state", state)
        put("involvement", involvement)
        put("sort", sort)
        put("labels", JsonArray(labels.map { JsonPrimitive(it) }))
        project?.let {
            put("machine", it.first)
            put("project", it.second)
            put("projectName", projectName)
        }
    }.toString()

    companion object {
        fun of(line: String): IssueFilter? = runCatching { Json.parseToJsonElement(line) }.getOrNull()?.let { j ->
            val project = j.text("machine")?.let { m -> j.text("project")?.let { m to it } }
            IssueFilter(j.text("state") ?: "open", j.text("involvement") ?: "all", j.text("sort") ?: "updated", j.list("labels").mapNotNull { (it as? JsonPrimitive)?.content }, null, project, j.words("projectName"))
        }
    }
}

/** The issues of all machines, one row for each. What was read stays for the next visit. Main thread. */
@Stable
class IssuesModel(private val scope: CoroutineScope, private val machines: () -> List<MachineCalls>, copies: PullCopies? = null) {
    private val kept = IssueCopies(copies)

    /** By machine, of the list [heldOf] names. */
    private val held = LinkedHashMap<String, HeldIssues>()
    private var heldOf: Any? = null
    var filter by mutableStateOf(IssueFilter())
        private set
    val query = TextFieldState()
    var rows by mutableStateOf<List<IssueRow>?>(null)
        private set
    var troubles by mutableStateOf<List<String>>(emptyList())
        private set

    /** Where a new one can be made: by the name of its project. */
    var scopes by mutableStateOf<List<Pair<IssueScope, String>>>(emptyList())
        private set
    private var work by mutableIntStateOf(0)
    val busy: Boolean get() = work > 0
    private var cursors by mutableStateOf<Map<String, JsonObject>>(emptyMap())
    val hasMore: Boolean get() = cursors.isNotEmpty()
    private var loading: Job? = null
    private var readAt = 0L

    fun shown() {
        if (rows == null || System.currentTimeMillis() - readAt > FRESH) load()
    }

    /** While the list is looked at: a machine that comes back is asked again. */
    suspend fun watch(): Unit = coroutineScope {
        for (m in machines()) launch { m.online.drop(1).collect { if (it) load() } }
    }

    fun narrow(next: IssueFilter) {
        if (next == filter) return
        filter = next
        rows = null
        load()
    }

    fun load(fresh: Boolean = false) {
        loading?.cancel()
        loading = scope.launch { busily { read(fresh, null) } }
    }

    fun more() {
        val from = cursors
        if (from.isEmpty() || busy) return
        loading = scope.launch { busily { read(false, from) } }
    }

    private suspend fun busily(body: suspend () -> Unit) {
        work++
        try {
            body()
        } finally {
            work--
        }
    }

    private suspend fun read(fresh: Boolean, from: Map<String, JsonObject>?) {
        val asked = filter
        val q = query.text.toString()
        val more = LinkedHashMap<String, List<IssueRow>>()
        val next = HashMap<String, JsonObject>()
        val wrong = ArrayList<String>()
        val places = LinkedHashMap<IssueScope, String>()
        val before = if (from == null) emptyList() else rows.orEmpty()
        val chosen = machines().filter { asked.project == null || asked.project.first == it.environmentId }
        val online = chosen.filter { it.online.value && (from == null || it.environmentId in from) }
        if (from == null && heldOf != asked to q) {
            held.clear()
            heldOf = asked to q
            for (m in chosen) kept.read(m.environmentId, asked.payload(q, null, false))?.let { held[m.environmentId] = it }
            if (held.isNotEmpty()) publish(held.keys.flatMap { held.shown(it) }, wrong, next)
        }
        val away = chosen.filter { !it.online.value }
        fun here(): List<IssueRow> = if (from == null) held.keys.flatMap { held.shown(it) } else before + more.values.flatten()
        fun said(): List<String> = (if (from == null) away.filter { held.shown(it.environmentId).isNotEmpty() }.map { "${it.name} is offline: saved issues shown" } else emptyList()) + wrong
        if (online.isEmpty()) {
            if (from == null) publish(here(), said().ifEmpty { listOf("No machine is there") }, next) else troubles = listOf("No machine is there")
            return
        }
        coroutineScope {
            online.map { m ->
            launch {
                val answer = m.ask("issues.list", asked.payload(q, from?.get(m.environmentId), fresh), LONG)
                val json = answer.value
                if (json == null) answer.trouble(m.name)?.let { wrong += if (answer is Answer.None) it else "${m.name}: $it" }
                else {
                    val got = withContext(Dispatchers.Default) { json.list("entries").map { rowOf(m.environmentId, it) } }
                    if (from == null) kept.write(scope, m.environmentId, asked.payload(q, null, false), json)
                    (json["nextCursors"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.let { next[m.environmentId] = it }
                    for (e in json.list("errors")) wrong += "${e.words("projectTitle")}: ${e.words("message")}"
                    for (t in json.list("trackers")) if (!t.flag("configured")) wrong += "${t.words("host")}: ${t.words("detail").ifEmpty { "This tracker cannot be read" }}"
                    for (s in json.list("scopes")) places[IssueScope(m.environmentId, s.words("projectId"), s.words("tracker"), s.words("host"), s.words("scope"))] = s.words("scope")
                    for (r in got) places.putIfAbsent(r.key.scope, r.key.scope.scope)
                    if (from != null) more[m.environmentId] = got
                    // A machine that did not answer keeps the rows it had.
                    else if (heldOf == asked to q) held[m.environmentId] = HeldIssues(got, false, places.keys.filter { it.environmentId == m.environmentId }.mapTo(HashSet()) { placeOf(it.host, it.scope) })
                }
                if (filter == asked && query.text.toString() == q) publish(here(), said(), next)
            }
            }.joinAll()
        }
        readAt = System.currentTimeMillis()
        if (filter != asked || query.text.toString() != q) return
        publish(here(), said(), next)
        if (places.isNotEmpty()) scopes = (if (from == null) emptyMap() else scopes.toMap()).plus(places).entries.map { it.key to it.value }.distinctBy { "${it.first.tracker}/${it.first.host}/${it.first.scope}" }
    }

    private fun publish(all: List<IssueRow>, wrong: List<String>, next: Map<String, JsonObject>) {
        rows = all.distinctBy { it.key.everywhere }.sortedByDescending { instantOf(if (filter.sort == "created") it.createdAt else it.updatedAt) }
        troubles = wrong.distinct()
        cursors = next
    }

    /** Whether [s]'s machine lets this phone make an issue there. */
    fun mayCreate(s: IssueScope): Boolean = machines().any { it.environmentId == s.environmentId && it.grants.value.may("issues.create") }

    /** Labels and people to choose from, of all the places the list is about, a few asked at once. */
    private suspend fun candidates(query: String): List<Candidates> = coroutineScope {
        val turns = Semaphore(8)
        scopes.filter { (s, _) -> filter.project == null || filter.project == s.environmentId to s.projectId }.mapNotNull { (s, _) ->
            machines().firstOrNull { it.environmentId == s.environmentId }?.let { m -> async { turns.withPermit { m.candidates(s, query) } } }
        }.awaitAll()
    }

    fun labelPicker() = Picker(searches = false) { q ->
        val all = candidates(q)
        val on = filter.labels
        val here = all.flatMap { it.labels }.distinctBy { it.name.lowercase() }.sortedBy { it.name.lowercase() }
        Picks((on.filter { l -> here.none { it.name == l } } + here.map { it.name }).map { Pick(it, it, it, on = it in on) }, all.any { it.isCut }, all.firstNotNullOfOrNull { it.trouble })
    }

    fun assigneePicker() = Picker(searches = true) { q ->
        val all = candidates(q)
        Picks(all.flatMap { it.people }.map { it.person }.distinctBy { it.login }.sortedBy { it.shown.lowercase() }.map { Pick(it.login, it, it.shown, it.login, Icons.User, it.login == filter.assignee?.login) }, all.any { it.isCut || q.isEmpty() && it.searches }, all.firstNotNullOfOrNull { it.trouble }, all.any { it.searches })
    }

    private companion object {
        const val FRESH = 60_000L
        const val LONG = 60_000L
    }
}

@Immutable
data class LinkedThread(val id: String, val title: String, val settled: Boolean, val archived: Boolean)

@Immutable
data class Template(val name: String, val about: String, val title: String, val body: String, val labels: List<String>, val assignees: List<String>)

/** One issue. Main thread. */
@Stable
class IssueModel(
    override val calls: MachineCalls, val key: IssueKey, override val tell: (String) -> Unit, main: CoroutineContext = Dispatchers.Main.immediate,
    private val machines: () -> List<MachineCalls> = { emptyList() },
) : AutoCloseable, WritesTo {
    /** Taps on signs, shown before the tracker has them. */
    val reactions = PendingReactions()

    /** Runs of workflows about it, on any machine. */
    var runs by mutableStateOf<List<WorkRun>>(emptyList())
        private set
    private val scope = CoroutineScope(SupervisorJob() + main)
    var issue by mutableStateOf<Loaded<Issue>>(Loaded.Waiting)
        private set
    var linked by mutableStateOf<List<LinkedThread>>(emptyList())
        private set
    private var work by mutableIntStateOf(0)
    val busy: Boolean get() = work > 0
    override val mayWrite: Boolean get() = calls.grants.value.may("issues.update")

    /** Words that were written and not sent, by what they are for. */
    override val unsent = Unsent()

    /** Writes on their way: none goes twice. */
    private val going = HashSet<String>()

    init {
        load()
        scope.launch { calls.grants.collect { issue.here?.let { if (it.mayWrite != mayWrite) issue = Loaded.Here(it.copy(mayWrite = mayWrite)) } } }
    }

    fun load(fresh: Boolean = false) {
        scope.launch {
            work++
            val answer = calls.ask("issues.detail", key.payload { if (fresh) put("refresh", true) }, LONG)
            val json = answer.value
            if (json != null) {
                val first = issue.here == null
                val now = withContext(Dispatchers.Default) { issueOf(key.environmentId, json, mayWrite) }
                // The session may have been read anew while this was.
                issue = Loaded.Here(if (now.mayWrite == mayWrite) now else now.copy(mayWrite = mayWrite))
                reactions.reported("", now.reactions)
                for (c in now.comments) reactions.reported(c.id, c.reactions)
                if (first || fresh) launch {
                    runs = runsAbout(machines(), calls, buildJsonObject {
                        put("subject", now.row.url)
                        put("issue", key.payload())
                    })
                }
            } else if (issue.here == null) issue = Loaded.Failed(answer.trouble(calls.name).orEmpty()) else answer.trouble(calls.name)?.let(tell)
            work--
        }
        scope.launch { calls.ask("issues.linkedThreads", key.payload()).value?.let { j -> linked = j.list("threads").map { LinkedThread(it.words("id"), it.words("title").ifEmpty { "Thread" }, it.flag("settled"), it.text("archivedAt") != null) } } }
    }

    fun older() {
        val now = issue.here ?: return
        val cursor = now.cursor ?: return
        scope.launch {
            work++
            val answer = calls.ask("issues.comments", key.payload { put("cursor", cursor) }, LONG)
            answer.value?.let { j -> issue = Loaded.Here(now.copy(comments = (j.list("comments").map(::commentOf) + now.comments).distinctBy { it.id }, cursor = j.text("nextCursor"))) } ?: answer.trouble(calls.name)?.let(tell)
            work--
        }
    }

    /** Asked of the issue as it stands then. */
    internal fun may(what: String): () -> Boolean = { issue.here?.may(what) != false }

    /**
     * Sends it once: nothing goes while another of the same [what] is on its way, and nothing is sent again by itself.
     * [then] hears why it was not taken, null when it was; [done] comes before that.
     */
    private fun order(what: String, method: String, then: (String?) -> Unit = { no -> no?.let(tell) }, done: () -> Unit = {}, body: JsonObjectBuilder.() -> Unit) {
        if (!going.add(what)) return then(STILL)
        scope.launch {
            work++
            try {
                val answer = calls.ask(method, key.payload(body), LONG)
                val no = answer.trouble(calls.name)
                if (no == null) done()
                then(if (answer is Answer.None) "$no. It may have been done: look before you try again" else no)
                if (no == null || answer is Answer.None) load(fresh = true)
            } finally {
                work--
                going -= what
            }
        }
    }

    fun comment(body: String, internal: Boolean?, then: (String?) -> Unit) = order("comment", "issues.comment", then, { unsent.taken("comment$internal", body) }) {
        put("body", body)
        if (internal != null) put("audience", if (internal) "internal" else "public")
    }

    fun move(state: String) = order("state", "issues.setState") { put("state", state) }
    fun title(t: String, then: (String?) -> Unit) = order("title", "issues.update", then, { unsent.taken("title", t) }) { put("title", t) }
    fun body(t: String, then: (String?) -> Unit) = order("body", "issues.update", then, { unsent.taken("body", t) }) { put("body", t) }

    fun labels(changes: List<Pair<Pick<Label>, Boolean>>) = amend("labels") { row ->
        val now = row.labels.map { it.name }
        val off = changes.filter { !it.second }.mapTo(HashSet()) { it.first.value.name }
        now.filter { it !in off } + changes.filter { it.second }.map { it.first.value.name }.filter { it !in now }
    }

    fun assign(changes: List<Pair<Pick<Candidate>, Boolean>>) = amend("assignees") { row ->
        val now = row.assignees.map { it.login }
        val off = changes.filter { !it.second }.mapTo(HashSet()) { it.first.value.person.login }
        // Those it has are named as the tracker addresses them, as far as that was said.
        now.filter { it !in off }.map { ids[it] ?: it } + changes.filter { it.second && it.first.value.person.login !in now }.map { it.first.value.id }
    }

    /**
     * T3's machines take only the whole list of [what]. So the issue is read anew at the tracker right before, and only what the
     * user changed is changed in that: what somebody else did since the page was read stays. Without that read nothing is
     * written. Goes on when the page is closed.
     */
    private fun amend(what: String, next: (IssueRow) -> List<String>) {
        if (!going.add(what)) return tell(STILL)
        scope.launch {
            work++
            try {
                withContext(NonCancellable) {
                    val read = calls.ask("issues.detail", key.payload { put("refresh", true) }, LONG)
                    val row = read.value?.let { rowOf(key.environmentId, it) } ?: return@withContext tell("Nothing was changed: ${read.trouble(calls.name) ?: "the issue could not be read"}")
                    val now = if (what == "labels") row.labels.map { it.name } else row.assignees.map { ids[it.login] ?: it.login }
                    val all = next(row)
                    // Somebody else did the same meanwhile.
                    if (all.toSet() == now.toSet()) return@withContext
                    val answer = calls.ask("issues.update", key.payload { put(what, JsonArray(all.map { JsonPrimitive(it) })) }, LONG)
                    answer.trouble(calls.name)?.let { tell(if (answer is Answer.None) "$it. It may have been done: look before you try again" else it) }
                }
                load(fresh = true)
            } finally {
                work--
                going -= what
            }
        }
    }

    private val ids = HashMap<String, String>()

    fun labelPicker(): Picker<Label> = labelPicker(calls, key.scope) { l -> issue.here?.row?.labels.orEmpty().any { it.name == l.name } }

    fun assigneePicker(): Picker<Candidate> = assigneePicker(calls, key.scope, { c -> ids[c.person.login] = c.id }) { c -> issue.here?.row?.assignees.orEmpty().any { it.login == c.person.login } }

    fun react(subject: String?, content: String, on: Boolean) {
        if (issue.here?.canReact != true) return tell("You can't do this here")
        val id = subject.orEmpty()
        fun host() = issue.here?.let { i -> if (subject == null) i.reactions else i.comments.firstOrNull { it.id == subject }?.reactions }.orEmpty()
        val entry = reactions.begin(id, content, on, host())
        scope.launch {
            val answer = calls.ask("issues.react", key.payload {
                subject?.let { put("subjectId", it) }
                put("content", content)
                put("reacted", on)
            }, LONG)
            val no = answer.trouble(calls.name)
            reactions.end(id, content, entry, no == null)
            reactions.reported(id, host())
            if (no != null) tell(no) else load(fresh = true)
        }
    }

    override fun close() = scope.cancel()

    internal companion object {
        const val LONG = 60_000L
    }
}

/** A new issue as it is written. */
@Stable
class NewIssue(val calls: MachineCalls, val scope: IssueScope, private val tell: (String) -> Unit, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val work = CoroutineScope(SupervisorJob() + main)
    val title = TextFieldState()
    val body = TextFieldState()
    var labels by mutableStateOf<List<String>>(emptyList())
    var assignees by mutableStateOf<List<Candidate>>(emptyList())
    var templates by mutableStateOf<List<Template>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set

    init {
        work.launch {
            templates = calls.ask("issues.templates", buildJsonObject { scope.put(this) }).value.list("templates").map { t ->
                Template(t.words("name"), t.words("about"), t.words("title"), t.words("body"), t.list("labels").mapNotNull { (it as? JsonPrimitive)?.content }, t.list("assignees").mapNotNull { (it as? JsonPrimitive)?.content })
            }
        }
    }

    fun labelPicker(): Picker<Label> = labelPicker(calls, scope) { it.name in labels }
    fun assigneePicker(): Picker<Candidate> = assigneePicker(calls, scope) { c -> assignees.any { it.person.login == c.person.login } }

    fun create(then: (IssueKey) -> Unit) {
        if (busy) return
        busy = true
        work.launch {
            val answer = calls.ask("issues.create", buildJsonObject {
                scope.put(this)
                put("title", title.text.toString().trim())
                put("body", body.text.toString())
                put("labels", JsonArray(labels.map { JsonPrimitive(it) }))
                put("assignees", JsonArray(assignees.map { JsonPrimitive(it.id) }))
            }, IssueModel.LONG)
            busy = false
            answer.value?.let { then(IssueKey(scope, it.words("key"))) } ?: answer.trouble(calls.name)?.let { tell(if (answer is Answer.None) "$it. It may have been made: look before you try again" else it) }
        }
    }

    override fun close() = work.cancel()
}
