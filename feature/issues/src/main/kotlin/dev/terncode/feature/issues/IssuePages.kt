package dev.terncode.feature.issues

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.TextField
import dev.terncode.design.components.divider
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.SavedViews
import dev.terncode.design.page.ViewsChip
import dev.terncode.design.page.choose
import dev.terncode.design.page.here
import dev.terncode.design.page.loaded
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.ago
import dev.terncode.feature.prose.Prose
import dev.terncode.feature.prose.ProsePictures
import dev.terncode.feature.pulls.PageLinks
import dev.terncode.feature.pulls.PagePictures
import dev.terncode.feature.pulls.Reactions
import dev.terncode.feature.pulls.Reacts
import dev.terncode.feature.pulls.WorkRun
import dev.terncode.feature.pulls.Writing
import dev.terncode.feature.pulls.instantOf
import dev.terncode.feature.pulls.pick
import dev.terncode.feature.pulls.pickOne
import dev.terncode.feature.pulls.write
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

private val States = listOf("open" to "Open", "closed" to "Closed", "all" to "All")
private val Involved = listOf("all" to "Everyone's", "assigned" to "Assigned to me", "authored" to "Mine", "mentioned" to "Mention me")

/** What the pages need of the app. */
interface IssueHost {
    fun back()
    fun link(address: String)
    fun copy(text: String)
    fun share(text: String)
    fun thread(id: String)
    fun pull(p: LinkedPull)

    /** Of the texts, null where none load. */
    val pictures: ProsePictures? get() = null

    fun run(run: WorkRun) {}

    /** A new thread about it. */
    fun start(issue: Issue)
}

/** The list under the command bar's scope. [bottom]: the room of what stands over its end. */
@Composable
fun IssuesList(theme: Theme, model: IssuesModel, projects: List<Triple<String, String, String>>, overlays: Overlays, bottom: Dp, views: SavedViews, onNew: (IssueScope) -> Unit, onOpen: (IssueKey) -> Unit) {
    LaunchedEffect(model) {
        model.shown()
        model.watch()
    }
    LaunchedEffect(model) {
        snapshotFlow { model.query.text.toString() }.drop(1).collectLatest {
            delay(350)
            model.load()
        }
    }
    Column(Modifier.fillMaxSize()) {
        HairlineProgress(theme, model.busy)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = bottom)) {
            item("find") { TextField(theme, model.query, "Search issues", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Icons.Search) }
            item("chips") { Chips(theme, model, projects, overlays, views, onNew) }
            items(model.troubles, { "t$it" }) { Text(it, Type.labelM, theme.status.warning, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), maxLines = 2) }
            val rows = model.rows
            if (rows == null) item("wait") { PageWords(theme, "Loading…") }
            else if (rows.isEmpty()) item("none") { PageWords(theme, "No issues here.") }
            else items(rows, { it.key.everywhere }) { r -> Line(theme, r) { onOpen(r.key) } }
            if (model.hasMore) item("more") { Box(Modifier.padding(16.dp)) { Button(theme, "Load more", Modifier.fillMaxWidth(), enabled = !model.busy) { model.more() } } }
        }
    }
}

@Composable
private fun Chips(theme: Theme, model: IssuesModel, projects: List<Triple<String, String, String>>, overlays: Overlays, views: SavedViews, onNew: (IssueScope) -> Unit) {
    val f = model.filter
    fun tone(on: Boolean) = if (on) ChipTone.Accent else ChipTone.Plain
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
        val places = model.scopes.filter { model.mayCreate(it.first) }
        if (places.isNotEmpty()) Chip(theme, "New", icon = Icons.Plus) {
            if (places.size == 1) onNew(places[0].first) else overlays.choose("New issue in", places.map { (s, name) -> Choice(s, name, s.tracker, Icons.Issue) }) { onNew(it) }
        }
        Chip(theme, Involved.first { it.first == f.involvement }.second, tone = tone(f.involvement != "all")) { overlays.choose("Whose", Involved.map { (w, t) -> Choice(w, t, selected = w == f.involvement) }) { model.narrow(f.copy(involvement = it)) } }
        Chip(theme, States.first { it.first == f.state }.second, tone = tone(f.state != "open")) { overlays.choose("State", States.map { (w, t) -> Choice(w, t, selected = w == f.state) }) { model.narrow(f.copy(state = it)) } }
        if (projects.size > 1) Chip(theme, f.projectName.ifEmpty { "All projects" }, tone = tone(f.project != null)) {
            overlays.choose("Project", listOf(Choice<Triple<String, String, String>?>(null, "All projects", selected = f.project == null)) + projects.map { p -> Choice<Triple<String, String, String>?>(p, p.third, icon = Icons.Folder, selected = f.project?.second == p.second) }) { p ->
                model.narrow(f.copy(project = p?.let { it.first to it.second }, projectName = p?.third.orEmpty()))
            }
        }
        ViewsChip(theme, views, overlays, f.line(), f == IssueFilter()) { line -> IssueFilter.of(line)?.let(model::narrow) }
        Chip(theme, if (f.labels.size > 1) "${f.labels.size} labels" else f.labels.firstOrNull() ?: "Labels", tone = tone(f.labels.isNotEmpty())) {
            overlays.pick("Labels", model.labelPicker(), "These trackers have no labels", MORE_LABELS) { all ->
                val off = all.filter { !it.second }.map { it.first.value }
                model.narrow(model.filter.copy(labels = (model.filter.labels - off.toSet() + all.filter { it.second }.map { it.first.value }).distinct()))
            }
        }
        // A tap on the one it is narrowed to takes that away.
        Chip(theme, f.assignee?.shown ?: "Assignee", tone = tone(f.assignee != null)) {
            overlays.pickOne("Assignee", model.assigneePicker(), "Nobody can be assigned here", MORE_PEOPLE) { model.narrow(model.filter.copy(assignee = if (it.on) null else it.value)) }
        }
        Chip(theme, if (f.sort == "updated") "Last changed" else "Newest", tone = tone(f.sort != "updated")) { model.narrow(f.copy(sort = if (f.sort == "updated") "created" else "updated")) }
    }
}

@Composable
private fun Line(theme: Theme, r: IssueRow, onClick: () -> Unit) = Row(Modifier.tap(theme, onClick = onClick).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp)) {
    Icon(if (r.isOpen) Icons.Issue else Icons.Check, if (r.isOpen) theme.status.success else theme.text.tertiary, Modifier.padding(top = 2.dp), size = 18.dp)
    Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) {
        Text(r.title, Type.bodyM, theme.text.primary, maxLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${r.displayKey} · ${r.project}" + if (r.comments > 0) " · ${r.comments} comment${if (r.comments == 1) "" else "s"}" else "", Type.labelM, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
            Text(ago(r.updatedAt), Type.labelM, theme.text.tertiary)
        }
        if (r.labels.isNotEmpty()) Labels(theme, r.labels.take(4))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Labels(theme: Theme, all: List<Label>, modifier: Modifier = Modifier) = FlowRow(modifier, Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
    for (l in all) Row(Modifier.surface(Color.Transparent, theme.stroke.strong, Radius.bar).padding(horizontal = 8.dp, vertical = 3.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        val dot = colorOf(l.color) ?: theme.text.tertiary
        Spacer(Modifier.size(8.dp).drawBehind { drawCircle(dot) })
        Text(l.name, Type.labelS, theme.text.secondary, maxLines = 1)
    }
}

internal fun colorOf(hex: String): Color? = hex.removePrefix("#").takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

@Composable
fun IssuePage(theme: Theme, model: IssueModel, overlays: Overlays, given: IssueHost) {
    val i = model.issue.here
    val url = i?.row?.url
    // Its text writes links and pictures without the tracker's address.
    val host = remember(given, url) { if (url == null) given else PageHost(given, PageLinks(model.key.scope.tracker, url)) }
    Page(
        theme, i?.row?.displayKey ?: "Issue", host::back, busy = model.busy,
        end = if (i == null) null else { { IconButton(theme, Icons.More, "More") { menu(model, overlays, host, i) } } },
        foot = if (i == null) null else {
            {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
                    if (i.may("comment")) Button(theme, "Comment", Modifier.weight(1f)) { comment(model, overlays, i) }
                    Button(theme, "Start a thread", Modifier.weight(1f), ButtonKind.Primary, Icons.Compose) { host.start(i) }
                }
            }
        },
    ) {
        loaded(theme, model.issue, { model.load() }) { issue ->
            item("head") { Head(theme, model, overlays, issue) }
            item("body") { if (issue.raw.isBlank()) PageWords(theme, "No description.") else Prose(theme, issue.body, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), pictures = host.pictures, onLink = host::link) }
            if (issue.canReact || issue.reactions.isNotEmpty()) model.reactions.over("", issue.reactions).takeIf { it.isNotEmpty() }?.let { all -> item("reacts") { Reacts(theme, all, Modifier.padding(horizontal = 20.dp)) { c, on -> model.react(null, c, on) } } }
            if (issue.pulls.isNotEmpty()) item("pulls") {
                SectionHeader(theme, "Pull requests", place = HeaderPlace.Group)
                CardGroup(theme) { issue.pulls.forEachIndexed { n, p -> ListRow(theme, p.title, if (n > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.PullRequest, "${p.repository}#${p.number} · ${p.state}" + if (p.closes) " · closes it" else "", { host.pull(p) }) { OpensEnd(theme) } } }
            }
            if (model.linked.isNotEmpty()) item("threads") {
                SectionHeader(theme, "Threads", place = HeaderPlace.Group)
                CardGroup(theme) { model.linked.forEachIndexed { n, t -> ListRow(theme, t.title, if (n > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.Thought, if (t.archived) "Archived" else if (t.settled) "Settled" else null, { host.thread(t.id) }) { OpensEnd(theme) } } }
            }
            if (model.runs.isNotEmpty()) item("runs") {
                SectionHeader(theme, "Workflow runs", place = HeaderPlace.Group)
                CardGroup(theme) { model.runs.forEachIndexed { n, r -> ListRow(theme, r.title, if (n > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.Workflow, r.about, { host.run(r) }) { OpensEnd(theme) } } }
            }
            item("activity") { SectionHeader(theme, "Activity", place = HeaderPlace.Group) }
            if (issue.cursor != null) item("older") { Button(theme, "Load older comments", Modifier.fillMaxWidth().padding(horizontal = 16.dp), enabled = !model.busy) { model.older() } }
            val all: List<Any> = (issue.comments.map { it.at to (it as Any) } + issue.events.map { it.at to (it as Any) }).sortedBy { instantOf(it.first) }.map { it.second }
            if (issue.lacksComments) item("quiet") { PageWords(theme, "The comments could not be loaded.") }
            else if (all.isEmpty()) item("quiet") { PageWords(theme, "Nothing has happened here yet.") }
            items(all, { if (it is IssueComment) "c${it.id}" else "e${(it as IssueEvent).id}" }) { a ->
                if (a is IssueComment) CommentCard(theme, model, overlays, host, issue, a) else (a as IssueEvent).let { e -> Text("${e.words} · ${ago(e.at)}", Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) }
            }
        }
    }
}

@Composable
private fun Head(theme: Theme, model: IssueModel, overlays: Overlays, issue: Issue) = Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
    val r = issue.row
    Text(r.title, Type.titleM, theme.text.primary, Modifier.semantics { heading() })
    Text("${r.author.ifEmpty { "Somebody" }} · ${r.project} · ${ago(r.createdAt)}", Type.labelM, theme.text.tertiary)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip(theme, r.state.replaceFirstChar { it.uppercase() }, tone = if (r.isOpen) ChipTone.Accent else ChipTone.Plain, icon = if (r.isOpen) Icons.Issue else Icons.Check) {
            if (!issue.may("setState")) overlays.toast("You may not change its state") else overlays.choose("State", issue.states.map { (name, open) -> Choice(name, name.replaceFirstChar { it.uppercase() }, icon = if (open) Icons.Issue else Icons.Check, selected = name == r.state) }) { if (it != r.state) model.move(it) }
        }
        if (issue.may("assignees") || r.assignees.isNotEmpty()) Chip(theme, if (r.assignees.isEmpty()) "Assign" else r.assignees.joinToString { it.shown }, icon = Icons.User) { if (issue.may("assignees")) assignees(model, overlays) }
        if (issue.may("labels") && r.labels.isEmpty()) Chip(theme, "Labels", icon = Icons.Tag) { labels(model, overlays) }
    }
    if (r.labels.isNotEmpty()) Labels(theme, r.labels, if (issue.may("labels")) Modifier.tap(theme, label = "Labels") { labels(model, overlays) } else Modifier)
}

private fun labels(model: IssueModel, overlays: Overlays) = overlays.pick("Labels", model.labelPicker(), NO_LABELS, MORE_LABELS, model::labels)

private fun assignees(model: IssueModel, overlays: Overlays) = overlays.pick("Assignees", model.assigneePicker(), NO_PEOPLE, MORE_PEOPLE, model::assign)

private const val NO_LABELS = "This tracker has no labels"
private const val NO_PEOPLE = "Nobody can be assigned here"

private fun comment(model: IssueModel, overlays: Overlays, issue: Issue) {
    fun write(internal: Boolean?) = overlays.write(model, Writing(if (internal == true) "Internal note" else "Comment", "Your comment", "Send", "comment$internal", may = model.may("comment")) { t, then -> model.comment(t, internal, then) })
    if (!issue.hasAudiences) return write(null)
    overlays.choose("Who reads it", listOf(Choice(true, "Internal note", "Only your team"), Choice(false, "Reply", "The customer too"))) { write(it) }
}

@Composable
private fun CommentCard(theme: Theme, model: IssueModel, overlays: Overlays, host: IssueHost, issue: Issue, c: IssueComment) {
    val reactions = model.reactions.over(c.id, c.reactions)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(14.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(c.author, Type.labelL, theme.text.primary, Modifier.weight(1f), maxLines = 1)
        if (c.isInternal) Text("Internal", Type.labelS, theme.status.warning)
        Text(ago(c.at), Type.labelS, theme.text.tertiary)
        IconButton(theme, Icons.More, "More about this comment", size = 18.dp) {
            val react = if (issue.canReact) Reactions.map { (k, sign) -> Choice(k, "$sign  ${k.replace('-', ' ')}", selected = reactions.any { it.content == k && it.mine }) } else emptyList()
            overlays.choose("Comment", listOfNotNull(if (c.url.isNotEmpty()) Choice("open", "Open on the tracker", icon = Icons.Link) else null) + react) { what -> if (what == "open") host.link(c.url) else model.react(c.id, what, reactions.none { it.content == what && it.mine }) }
        }
    }
    Prose(theme, c.body, Modifier.padding(top = 4.dp), pictures = host.pictures, onLink = host::link)
    if (reactions.isNotEmpty()) Reacts(theme, reactions, Modifier.padding(top = 8.dp)) { k, on -> model.react(c.id, k, on) }
    }
}

/** The app's [IssueHost] for the text of one issue. */
private class PageHost(private val under: IssueHost, private val links: PageLinks) : IssueHost by under {
    override fun link(address: String) = under.link(links.resolve(address))
    override val pictures: ProsePictures? = under.pictures?.let { PagePictures(it, links) }
}

private fun menu(model: IssueModel, overlays: Overlays, host: IssueHost, i: Issue) {
    val all = buildList<Choice<() -> Unit>> {
        if (i.may("edit")) {
            add(Choice({ overlays.write(model, Writing("Edit title", "Title", "Save", "title", i.row.title, long = false, may = model.may("edit")) { t, then -> model.title(t, then) }) }, "Edit the title", icon = Icons.Pencil))
            add(Choice({ overlays.write(model, Writing("Edit description", "Description", "Save", "body", i.raw, mayBeEmpty = true, may = model.may("edit")) { t, then -> model.body(t, then) }) }, "Edit the description", icon = Icons.Pencil))
        }
        if (i.may("labels")) add(Choice({ labels(model, overlays) }, "Labels", icon = Icons.Tag))
        if (i.canReact) add(Choice({ overlays.choose("React", Reactions.map { (k, s) -> Choice(k, "$s  ${k.replace('-', ' ')}") }) { k -> model.react(null, k, model.reactions.over("", i.reactions).none { it.content == k && it.mine }) } }, "React", icon = Icons.Star))
        add(Choice({ host.link(i.row.url) }, "Open on the tracker", icon = Icons.Link))
        add(Choice({ host.copy(i.row.url) }, "Copy link", icon = Icons.Copy))
        add(Choice({ host.share(i.row.url) }, "Share", icon = Icons.Share))
        add(Choice({ model.load(fresh = true) }, "Read again", icon = Icons.Refresh))
    }
    overlays.choose(i.row.displayKey, all, find = false) { it() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewIssuePage(theme: Theme, model: NewIssue, overlays: Overlays, onMade: (IssueKey) -> Unit, onBack: () -> Unit) {
    Page(
        theme, "New issue", onBack, busy = model.busy,
        foot = { Button(theme, "Create", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), ButtonKind.Primary, enabled = model.title.text.isNotBlank() && !model.busy) { model.create(onMade) } },
    ) {
        item("where") { PageWords(theme, "In ${model.scope.scope}") }
        item("words") {
            Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
                TextField(theme, model.title, "Title")
                TextArea(theme, model.body, "Description, in Markdown")
            }
        }
        item("chips") {
            FlowRow(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                if (model.templates.isNotEmpty()) Chip(theme, "Template", icon = Icons.File) {
                    overlays.choose("Template", model.templates.map { Choice(it, it.name, it.about) }) { t ->
                        if (t.title.isNotEmpty() && model.title.text.isBlank()) model.title.edit { replace(0, length, t.title) }
                        // What was written stays.
                        model.body.edit { if (toString().isBlank()) replace(0, length, t.body) else append("\n\n" + t.body) }
                        model.labels = (model.labels + t.labels).distinct()
                        model.assignees = (model.assignees + t.assignees.map { Candidate(it, Person(it, "")) }).distinctBy { it.person.login }
                    }
                }
                Chip(theme, if (model.labels.isEmpty()) "Labels" else model.labels.joinToString(), icon = Icons.Tag) {
                    overlays.pick("Labels", model.labelPicker(), NO_LABELS, MORE_LABELS) { all -> for ((p, on) in all) model.labels = if (on) model.labels + p.value.name else model.labels - p.value.name }
                }
                Chip(theme, if (model.assignees.isEmpty()) "Assign" else model.assignees.joinToString { it.person.shown }, icon = Icons.User) {
                    overlays.pick("Assignees", model.assigneePicker(), NO_PEOPLE, MORE_PEOPLE) { all -> for ((p, on) in all) model.assignees = model.assignees.filter { it.person.login != p.value.person.login } + if (on) listOf(p.value) else emptyList() }
                }
            }
        }
    }
}
