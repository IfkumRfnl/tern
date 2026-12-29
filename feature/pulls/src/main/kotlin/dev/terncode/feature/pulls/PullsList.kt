package dev.terncode.feature.pulls

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.get
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.page.Choice
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.SavedViews
import dev.terncode.design.page.ViewsChip
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What the list is narrowed to. A saved view is one with a name. */
data class PullFilter(
    val state: String = "open", val involvement: String = "all", val draft: String = "", val review: String = "", val checks: String = "",
    val labels: List<String> = emptyList(), val author: String = "", val project: Pair<String, String>? = null, val projectName: String = "",
) {
    val isPlain: Boolean get() = draft.isEmpty() && review.isEmpty() && checks.isEmpty() && labels.isEmpty() && author.isEmpty()

    /** Qualifiers typed into [query] (T3 `parsePullRequestQuery`) outrank the menu's; label groups of both apply together. */
    fun payload(query: String, cursors: JsonObject?): JsonObject = buildJsonObject {
        val typed = PullQuery.parse(query)
        put("state", state)
        if (involvement != "all") put("involvement", involvement)
        project?.let { put("projectId", it.second) }
        put("limit", LIMIT)
        if (typed.text.isNotBlank()) put("query", typed.text)
        cursors?.let { put("cursors", it) }
        val draft = typed.draft ?: draft
        val review = typed.review ?: review
        val checks = typed.checks ?: checks
        val author = typed.author ?: if (typed.authorsDiffer) "" else author
        val groups = (labels.map { listOf(it) } + typed.labels).distinctBy { g -> g.map { it.trim().lowercase() }.toSortedSet().toString() }.take(10)
        if (draft.isNotEmpty() || review.isNotEmpty() || checks.isNotEmpty() || author.isNotEmpty() || groups.isNotEmpty() || typed.excludedLabels.isNotEmpty()) putJsonObject("filters") {
            if (draft.isNotEmpty()) put("draft", draft)
            if (review.isNotEmpty()) put("review", review)
            if (checks.isNotEmpty()) put("checks", checks)
            if (groups.isNotEmpty()) put("labels", JsonArray(groups.map { g -> JsonArray(g.map(::JsonPrimitive)) }))
            if (typed.excludedLabels.isNotEmpty()) put("excludedLabels", JsonArray(typed.excludedLabels.map(::JsonPrimitive)))
            if (author.isNotEmpty()) put("author", author)
        }
    }

    /** One line, for a saved view; [of] reads it. */
    fun line(): String = buildJsonObject {
        put("state", state)
        put("involvement", involvement)
        put("draft", draft)
        put("review", review)
        put("checks", checks)
        put("labels", JsonArray(labels.map { JsonPrimitive(it) }))
        put("author", author)
        project?.let {
            put("machine", it.first)
            put("project", it.second)
            put("projectName", projectName)
        }
    }.toString()

    companion object {
        private const val LIMIT = 50

        fun of(line: String): PullFilter? = runCatching { Json.parseToJsonElement(line) }.getOrNull()?.let { j ->
            val project = j.text("machine")?.let { m -> j.text("project")?.let { m to it } }
            PullFilter(j.text("state") ?: "open", j.text("involvement") ?: "all", j.words("draft"), j.words("review"), j.words("checks"), j.list("labels").mapNotNull { (it as? JsonPrimitive)?.content }, j.words("author"), project, j.words("projectName"))
        }
    }
}

/** The pull requests of all machines, one row for each. What was read stays for the next visit. Main thread. */
@Stable
class PullsModel(private val scope: CoroutineScope, private val machines: () -> List<MachineCalls>, copies: PullCopies? = null) {
    private val kept = ListCopies(copies)
    var filter by mutableStateOf(PullFilter())
        private set
    val query = TextFieldState()
    var rows by mutableStateOf<List<PullRow>?>(null)
        private set

    /** What could not be read, in one line; [details] say more. */
    var troubles by mutableStateOf<List<String>>(emptyList())
        private set
    var hidesTroubles by mutableStateOf(false)
    private var work by mutableIntStateOf(0)
    val busy: Boolean get() = work > 0
    private var cursors: Map<String, JsonObject> = emptyMap()
    val hasMore: Boolean get() = cursorsState
    private var cursorsState by mutableStateOf(false)
    private var loading: Job? = null
    private var watching: Job? = null
    private var readAt = 0L

    fun shown() {
        if (rows == null || System.currentTimeMillis() - readAt > FRESH) load()
        watching?.cancel()
        watching = scope.launch {
            for (m in machines()) launch {
                m.follow("pullRequests.subscribeRefreshes").collect { if (it is Told.Value) load() }
            }
        }
    }

    fun rest() {
        watching?.cancel()
        watching = null
    }

    fun narrow(next: PullFilter) {
        if (next == filter) return
        filter = next
        rows = null
        load()
    }

    /** Asks the hosts once more, not only the machine's memory. */
    fun refresh() = load(fresh = true)

    /** A row's `pullRequests.runAction` (close, reopen, ready, draft); the list is read anew when it is done. */
    fun act(r: PullRow, action: String, tell: (String) -> Unit) {
        val m = machines().firstOrNull { it.environmentId == r.key.environmentId } ?: return tell("The machine is not there")
        scope.launch {
            work++
            try {
                // Rows say little: whether it may be done now is the detail's to say (T3 `canPerformPullRequestAction`).
                val detail = m.ask("pullRequests.detail", r.key.payload(), LONG)
                said(detail, m.name)?.let { return@launch tell(it) }
                val pull = withContext(Dispatchers.Default) { Pull(r.key, detail.value!!, m.grants.value.may("pullRequests.runAction")) }
                if (!pull.can(action)) return@launch tell("This cannot be done to it now")
                val answer = m.ask("pullRequests.runAction", r.key.payload { put("action", action) }, LONG)
                said(answer, m.name)?.let { return@launch tell(it) }
                load(fresh = true)
            } finally {
                work--
            }
        }
    }

    /** A page read the detail: its row says at once whether it conflicts (T3 `withObservedPullRequestMergeability`). */
    fun observed(p: Pull) {
        val now = rows ?: return
        val i = now.indexOfFirst { it.key.everywhere == p.key.everywhere }
        val row = now.getOrNull(i) ?: return
        val next = row.withVerdict(p)
        if (next !== row) rows = now.toMutableList().also { it[i] = next }
    }

    fun load(fresh: Boolean = false) {
        loading?.cancel()
        loading = scope.launch {
            work++
            try {
                read(fresh)
            } finally {
                work--
            }
        }
    }

    private suspend fun read(fresh: Boolean) {
        val asked = filter
        val q = query.text.toString()
        val found = HashMap<String, List<PullRow>>()
        val next = HashMap<String, JsonObject>()
        val wrong = ArrayList<String>()
        val online = targets(asked)
        // A machine that is away shows what was kept of it, as T3 does.
        val away = machines().filter { !it.online.value && (asked.project == null || asked.project.first == it.environmentId) }
        for (m in away) kept.read(m.environmentId, asked.payload(q, null))?.let { found[m.environmentId] = it; wrong += "${m.name} is offline: saved pull requests shown" }
        if (online.isEmpty()) {
            rows = if (found.isEmpty()) rows ?: emptyList() else found.values.flatten().sortedByDescending { it.updatedAt }.distinctBy { it.key.everywhere }
            troubles = wrong.ifEmpty { listOf(if (away.isEmpty()) "No machine is there" else "Environment offline. Reconnect to load pull requests that aren't saved on this device.") }
            cursors = emptyMap()
            cursorsState = false
            return
        }
        coroutineScope {
            online.map { m ->
            launch {
                if (fresh) m.ask("pullRequests.invalidate")
                val payload = asked.payload(q, null)
                val answer = m.ask("pullRequests.list", payload, LONG)
                answer.value?.let { kept.write(scope, m.environmentId, payload, it) }
                take(m, answer, found, next, wrong)
                if (filter == asked && query.text.toString() == q) publish(found.values.flatten(), wrong, next)
            }
            }.joinAll()
        }
        readAt = System.currentTimeMillis()
        if (filter == asked && query.text.toString() == q) {
            publish(found.values.flatten(), wrong, next)
            stats()
        }
    }

    private fun targets(f: PullFilter) = machines().filter { it.online.value && (f.project == null || f.project.first == it.environmentId) }

    private suspend fun take(m: MachineCalls, answer: Answer, found: HashMap<String, List<PullRow>>, next: HashMap<String, JsonObject>, wrong: ArrayList<String>) {
        val json = answer.value
        if (json == null) {
            said(answer, m.name)?.let { wrong += if (answer is Answer.None) it else "${m.name}: $it" }
            return
        }
        found[m.environmentId] = found[m.environmentId].orEmpty() + withContext(Dispatchers.Default) { json.list("entries").map { rowOf(m.environmentId, it) } }
        (json["nextCursors"] as? JsonObject)?.takeIf { it.isNotEmpty() }?.let { next[m.environmentId] = it }
        for (e in json.list("errors")) wrong += "${e.words("projectTitle")}: ${e.words("message")}"
    }

    private fun publish(all: List<PullRow>, wrong: List<String>, next: Map<String, JsonObject>) {
        val known = rows.orEmpty().associateBy { it.key.everywhere }
        rows = all.sortedByDescending { it.updatedAt }.distinctBy { it.key.everywhere }.map { r ->
            val before = known[r.key.everywhere]
            if (before != null && r.added == 0 && r.removed == 0 && before.updatedAt == r.updatedAt) r.copy(added = before.added, removed = before.removed) else r
        }
        troubles = wrong.distinct()
        cursors = next
        cursorsState = next.isNotEmpty()
    }

    fun more() {
        val from = cursors
        if (from.isEmpty() || busy) return
        scope.launch {
            work++
            try {
                val found = HashMap<String, List<PullRow>>()
                val next = HashMap<String, JsonObject>()
                val wrong = ArrayList(troubles)
                machines().filter { it.environmentId in from && it.online.value }.map { m -> launch { take(m, m.ask("pullRequests.list", filter.payload(query.text.toString(), from[m.environmentId]), LONG), found, next, wrong) } }.joinAll()
                publish(rows.orEmpty() + found.values.flatten(), wrong, next)
                stats()
            } finally {
                work--
            }
        }
    }

    /** Lines added and removed: hosts' lists leave them out. */
    private fun stats() {
        val wanted = rows.orEmpty().filter { it.added == 0 && it.removed == 0 }.take(100).groupBy { it.key.environmentId }
        for ((id, all) in wanted) scope.launch {
            val m = machines().firstOrNull { it.environmentId == id } ?: return@launch
            val json = m.ask("pullRequests.listStats", buildJsonObject { put("refs", JsonArray(all.map { it.key.payload() })) }, LONG).value ?: return@launch
            val by = json.list("stats").associate { s -> "${s.words("repository")}#${s.words("number").ifEmpty { s["number"].toString() }}" to ((s["additions"].toString().toIntOrNull() ?: 0) to (s["deletions"].toString().toIntOrNull() ?: 0)) }
            rows = rows?.map { r -> by["${r.key.repository}#${r.key.number}"]?.takeIf { r.key.environmentId == id }?.let { r.copy(added = it.first, removed = it.second) } ?: r }
        }
    }

    /** Labels or authors to choose from; the hosts search past their first page (T3 PullRequestFilterSearchScreen). */
    suspend fun options(kind: String, query: String): Picks<String> {
        val f = filter
        val on = if (kind == "labels") f.labels else listOf(f.author).filter { it.isNotEmpty() }
        val field = if (kind == "labels") "name" else "login"
        var no: String? = null
        val all = coroutineScope {
            targets(f).map { m ->
                async {
                    val answer = m.ask("pullRequests.filterOptions", buildJsonObject {
                        put("kind", kind)
                        f.project?.let { put("projectId", it.second) }
                        if (query.isNotEmpty()) put("query", query)
                    }, LONG)
                    said(answer, m.name)?.let { no = it }
                    answer.value
                }
            }.awaitAll()
        }
        fun pick(name: String, about: String? = null) = Pick(name.lowercase(), name, name, about, on = on.any { it.equals(name, true) })
        val names = all.flatMap { it.list(kind) }.map { pick(it.words(field), if (kind == "labels") null else it.words("name").ifEmpty { null }) }
        val had = if (query.isEmpty()) on.map { pick(it) } else emptyList()
        return Picks((had + names.sortedBy { it.key }).distinctBy { it.key }, all.any { it.flag("truncated") }, no)
    }

    private companion object {
        const val FRESH = 60_000L
        const val LONG = 60_000L
    }
}

private val SEARCH = KeyboardOptions(capitalization = KeyboardCapitalization.None, imeAction = ImeAction.Search)
private val States = listOf("open" to "Open", "merged" to "Merged", "closed" to "Closed", "all" to "All")
private val Involved = listOf("all" to "Everyone's", "reviewing" to "To review", "authored" to "Mine")

/** The list under the command bar's scope. [bottom]: the room of what stands over its end. */
@Composable
fun PullsList(theme: Theme, model: PullsModel, projects: List<Triple<String, String, String>>, overlays: Overlays, bottom: Dp, views: SavedViews, host: PullRowHost? = null, onOpen: (PullKey) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(model) { model.shown() }
    LaunchedEffect(model) {
        snapshotFlow { model.query.text.toString() }.drop(1).collectLatest {
            delay(350)
            model.load()
        }
    }
    val list = rememberLazyListState()
    Column(Modifier.fillMaxSize()) {
        HairlineProgress(theme, model.busy)
        LazyColumn(Modifier.weight(1f), list, androidx.compose.foundation.layout.PaddingValues(bottom = bottom)) {
            item("find") { TextField(theme, model.query, "Search pull requests", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Icons.Search, keyboard = SEARCH, onDone = {
                    keyboard?.hide()
                    // A pull request's address opens it, as a tap on that link would.
                    if (host?.find(model.query.text.toString().trim()) == true) model.query.clearText()
                }) }
            item("chips") { Chips(theme, model, projects, overlays, views) }
            if (model.troubles.isNotEmpty() && !model.hidesTroubles) item("troubles") { Troubles(theme, model, overlays) }
            val rows = model.rows
            if (rows == null) item("wait") { PageWords(theme, "Loading…") }
            else if (rows.isEmpty()) item("none") { PageWords(theme, "No pull requests here.") }
            else {
                items(rows, { it.key.everywhere }) { r -> PullLine(theme, r, host?.let { h -> { rowMenu(r, model, overlays, h) } }, host?.avatars) { onOpen(r.key) } }
                if (model.hasMore) item("more") { Box(Modifier.padding(16.dp)) { Button(theme, "Load more", Modifier.fillMaxWidth(), enabled = !model.busy) { model.more() } } }
            }
        }
    }
}

@Composable
private fun Chips(theme: Theme, model: PullsModel, projects: List<Triple<String, String, String>>, overlays: Overlays, views: SavedViews) {
    val f = model.filter
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
        fun tone(on: Boolean) = if (on) ChipTone.Accent else ChipTone.Plain
        Chip(theme, Involved.first { it.first == f.involvement }.second, tone = tone(f.involvement != "all")) { overlays.choose("Whose", Involved.map { (w, t) -> Choice(w, t, selected = w == f.involvement) }) { model.narrow(f.copy(involvement = it)) } }
        Chip(theme, States.first { it.first == f.state }.second, tone = tone(f.state != "open")) { overlays.choose("State", States.map { (w, t) -> Choice(w, t, selected = w == f.state) }) { model.narrow(f.copy(state = it)) } }
        if (projects.size > 1) Chip(theme, f.projectName.ifEmpty { "All projects" }, tone = tone(f.project != null)) {
            overlays.choose("Project", listOf(Choice<Triple<String, String, String>?>(null, "All projects", selected = f.project == null)) + projects.map { p -> Choice(p, p.third, icon = Icons.Folder, selected = f.project?.second == p.second) }) { p ->
                model.narrow(f.copy(project = p?.let { it.first to it.second }, projectName = p?.third.orEmpty()))
            }
        }
        Chip(theme, if (f.isPlain) "More" else "Filtered", tone = tone(!f.isPlain)) { more(model, overlays) }
        ViewsChip(theme, views, overlays, f.line(), f == PullFilter()) { line -> PullFilter.of(line)?.let(model::narrow) }
    }
}

private fun more(model: PullsModel, overlays: Overlays) {
    val f = model.filter
    fun pick(title: String, all: List<Pair<String, String>>, now: String, put: (String) -> Unit) = overlays.choose(title, all.map { (w, t) -> Choice(w, t, selected = w == now) }, done = put)
    overlays.choose(
        "Filter",
        listOf(
            Choice(0, "Drafts", mapOf("" to "Shown", "only" to "Only drafts", "hide" to "Hidden")[f.draft]), Choice(1, "Review", f.review.replace('-', ' ').ifEmpty { "Any" }),
            Choice(2, "Checks", f.checks.ifEmpty { "Any" }), Choice(3, "Labels", f.labels.joinToString().ifEmpty { "Any" }), Choice(4, "Author", f.author.ifEmpty { "Anyone" }), Choice(5, "Clear the filters"),
        ),
    ) {
        when (it) {
            0 -> pick("Drafts", listOf("" to "Shown", "only" to "Only drafts", "hide" to "Hidden"), f.draft) { v -> model.narrow(f.copy(draft = v)) }
            1 -> pick("Review", listOf("" to "Any", "approved" to "Approved", "changes-requested" to "Changes requested", "review-required" to "Review required", "none" to "None yet"), f.review) { v -> model.narrow(f.copy(review = v)) }
            2 -> pick("Checks", listOf("" to "Any", "passing" to "Passing", "failing" to "Failing"), f.checks) { v -> model.narrow(f.copy(checks = v)) }
            3 -> overlays.pick("Labels", Picker(searches = true, always = true) { q -> model.options("labels", q) }, "No labels here", "") { all ->
                val off = all.filter { !it.second }.map { it.first.key }
                model.narrow(f.copy(labels = f.labels.filter { it.lowercase() !in off } + all.filter { it.second }.map { it.first.value }))
            }
            4 -> overlays.pickOne("Author", Picker(searches = true, always = true) { q -> model.options("authors", q) }, "Nobody here", "") { p -> model.narrow(f.copy(author = if (p.on) "" else p.value)) }
            else -> model.narrow(PullFilter(f.state, f.involvement, project = f.project, projectName = f.projectName))
        }
    }
}

/** Why, in full: the reason is what can be acted on. */
private fun Overlays.notRead(troubles: List<String>) = openSheet("Not read") { _ ->
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp)) {
        SheetHeader(theme, "Not read")
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(16.dp)) {
            for (t in troubles) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(t.substringBefore(": "), Type.bodyM, theme.text.primary)
                t.substringAfter(": ", "").takeIf { it.isNotEmpty() }?.let { Text(it, Type.labelM, theme.text.secondary) }
            }
        }
    }
}

/** One banner for all of them. */
@Composable
private fun Troubles(theme: Theme, model: PullsModel, overlays: Overlays) = Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    val n = model.troubles.size
    Text(if (n == 1) model.troubles[0] else "$n repositories could not be read", Type.labelM, theme.status.warning, Modifier.weight(1f), maxLines = 4)
    if (n > 1) Button(theme, "Show", small = true) { overlays.notRead(model.troubles) }
    dev.terncode.design.components.IconButton(theme, Icons.Close, "Dismiss") { model.hidesTroubles = true }
}
