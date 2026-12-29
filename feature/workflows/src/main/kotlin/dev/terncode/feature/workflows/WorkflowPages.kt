package dev.terncode.feature.workflows

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.Text
import dev.terncode.design.components.divider
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.page.here
import dev.terncode.design.page.loaded
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.ago
import dev.terncode.design.tokens.localDateTime
import dev.terncode.feature.prose.Prose
import dev.terncode.feature.prose.ProseText

/** What the pages need of the app. */
interface WorkflowHost {
    fun run(environmentId: String, id: String)
    fun thread(environmentId: String, id: String)
    fun subject(environmentId: String, s: Subject)
    fun link(address: String)
}

@Composable
fun WorkflowsList(theme: Theme, model: WorkflowsModel, overlays: Overlays, host: WorkflowHost, bottom: Dp) {
    DisposableEffect(model) {
        model.shown()
        onDispose(model::rest)
    }
    val needs = model.needs
    val running = model.running
    val needsCount = model.needsCount
    val unlisted = model.unlisted
    val tab = model.tab ?: if (needsCount > 0) RunTab.Needs else if (running.isNotEmpty()) RunTab.Running else RunTab.All
    Column(Modifier.fillMaxSize()) {
        HairlineProgress(theme, !model.isKnown)
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = bottom)) {
            item("tabs") {
                Segmented(theme, RunTab.entries.map { t -> Segment(t.title + when (t) {
                    RunTab.Needs -> if (needsCount == 0) "" else " $needsCount"
                    RunTab.Running -> if (running.isEmpty()) "" else " ${running.size}"
                    RunTab.All -> ""
                }) }, tab.ordinal, "Runs", Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { model.tab = RunTab.entries[it] }
            }
            items(model.problems, { "p$it" }) { PageWords(theme, it, bad = true) }
            if (model.trouble.isNotEmpty()) item("trouble") { PageWords(theme, model.trouble) }
            if (!model.isKnown) item("wait") { PageWords(theme, "Loading…") }
            else when (tab) {
                RunTab.Needs -> {
                    val kinds = model.kinds
                    val kind = model.kind
                    if (kinds.isNotEmpty()) item("kinds") {
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp), Arrangement.spacedBy(8.dp)) {
                            Chip(theme, "All kinds", tone = if (kind == null) ChipTone.Accent else ChipTone.Plain) { model.narrow(null) }
                            for (k in kinds) Chip(theme, "${k.label} ${k.count}", tone = if (kind == k.kind) ChipTone.Accent else ChipTone.Plain) { model.narrow(k.kind) }
                        }
                    }
                    val asks = if (kind == null) model.asks else model.asks.filter { model.kindOf(it) == kind }
                    if (kind != null && asks.isEmpty()) item("none") { PageWords(theme, "No questions of this kind wait on you.") }
                    else if (needs.isEmpty() && unlisted == null) item("none") { PageWords(theme, "Nothing waits on you.") }
                    items(asks, { it.key }) { a -> AskCard(theme, model, overlays, host, a, model.find(a.environmentId, a.runId)) }
                    if (kind == null) runs(theme, needs.filter { it.status == "paused" }, host)
                    if (unlisted != null) item("unlisted") { PageWords(theme, unlistedWords(unlisted)) }
                }
                RunTab.Running -> {
                    if (running.isEmpty()) item("none") { PageWords(theme, "Nothing runs.") }
                    runs(theme, running, host)
                }
                RunTab.All -> {
                    val all = model.top
                    if (all.isEmpty() && unlisted == null) item("none") { PageWords(theme, "No workflow has run yet. They are written as scripts on the machine, and switched on in Labs.") }
                    val skipped = all.count { it.status == "skipped" && it.parent == null }
                    runs(theme, if (model.showSkipped) all else all.filter { !(it.status == "skipped" && it.parent == null) }, host)
                    if (skipped > 0) item("skipped") {
                        Text(
                            if (model.showSkipped) "Hide skipped" else "Show $skipped skipped", Type.labelM, theme.text.tertiary,
                            Modifier.tap(theme) { model.showSkipped = !model.showSkipped }.fillMaxWidth().padding(16.dp),
                        )
                    }
                }
            }
        }
    }
}

private fun LazyListScope.runs(theme: Theme, all: List<Run>, host: WorkflowHost) = items(all, { it.environmentId + it.id }) { r ->
    Row(Modifier.tap(theme) { host.run(r.environmentId, r.id) }.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp)) {
        Icon(markOf(r.status), inkOf(theme, r.status), Modifier.padding(top = 2.dp), size = 18.dp)
        Column(Modifier.weight(1f)) {
            Text(r.title, Type.bodyM, theme.text.primary, maxLines = 2)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(rowWords(r), Type.labelM, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
                Text(ago(r.startedAt), Type.labelM, theme.text.tertiary)
            }
        }
    }
}

/** What a row says under its title: where the run is, then its workflow and why. */
internal fun rowWords(r: Run): String {
    val failed = r.progress?.failed?.takeIf { it > 0 }?.let { "$it failed" }.orEmpty()
    return listOf(r.phase, failed, r.workflow, r.detail).filter { it.isNotEmpty() && it != r.title }.joinToString(" · ")
}

/** The list holds only the newest runs that wait on a person; it says how many more there are. */
internal fun unlistedWords(u: Unlisted): String {
    fun count(n: Int, one: String) = if (n == 1) "1 more $one" else "$n more ${one}s"
    val what = when {
        u.runs == 0 -> count(u.questions, "question")
        u.questions == 0 -> count(u.runs, "run")
        else -> count(u.runs, "run") + " and " + count(u.questions, "question")
    }
    val verb = if (u.runs + u.questions == 1) "waits on you and is" else "wait on you and are"
    return "$what $verb not in this list: it holds only the newest."
}

private fun markOf(status: String): IconShape = when (status) {
    "running" -> Icons.Workflow
    "waiting" -> Icons.Clock
    "paused" -> Icons.Warning
    "completed" -> Icons.Check
    "failed", "stopped", "cancelled" -> Icons.Close
    else -> Icons.Dot
}

private fun inkOf(theme: Theme, status: String): Color = when (status) {
    "running" -> theme.accent.text
    "waiting", "paused" -> theme.status.warning
    "completed" -> theme.status.success
    "failed", "stopped" -> theme.status.dangerText
    else -> theme.text.tertiary
}

@Composable
internal fun AskCard(theme: Theme, model: WorkflowsModel, overlays: Overlays, host: WorkflowHost, a: Ask, run: Run?) = Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(14.dp), Arrangement.spacedBy(10.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(run?.title ?: "Run", Type.labelM, theme.text.tertiary, Modifier.weight(1f), maxLines = 1)
        Text(ago(a.askedAt), Type.labelS, theme.text.tertiary)
    }
    Text(a.title, Type.bodyL, theme.text.primary)
    if (a.body.isNotBlank()) Prose(theme, remember(a.body) { ProseText.of(a.body) }, onLink = host::link)
    for ((label, url) in a.links) Text(label, Type.labelL, theme.accent.text, Modifier.tap(theme) { host.link(url) }.padding(vertical = 6.dp))
    for (c in a.choices) {
        Button(theme, c.value, Modifier.fillMaxWidth(), if (c == a.choices.first()) ButtonKind.Primary else ButtonKind.Secondary) {
            if (c.needsReason) overlays.ask(c.value, "Why, in a sentence", "Answer", long = true) { model.answer(a, c.value, it) } else model.answer(a, c.value, "")
        }
        if (c.about.isNotEmpty()) Text(c.about, Type.labelM, theme.text.tertiary)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (a.choices.any { !it.needsReason }) Button(theme, "Answer with a reason", kind = ButtonKind.Quiet, small = true) {
            overlays.choose("Answer", a.choices.map { Choice(it.value, it.value, it.about.ifEmpty { null }) }) { v -> overlays.ask(v, "Why, in a sentence", "Answer", long = true) { model.answer(a, v, it) } }
        }
        if (a.threadId != null) Button(theme, "Ask the agent first", kind = ButtonKind.Quiet, small = true) { host.thread(a.environmentId, a.threadId) }
    }
    if (a.choices.isEmpty()) Text("It can be answered where it was asked.", Type.labelM, theme.text.tertiary)
}

@Composable
fun RunPage(theme: Theme, list: WorkflowsModel, model: RunModel, environmentId: String, id: String, overlays: Overlays, host: WorkflowHost, onBack: () -> Unit) {
    DisposableEffect(list) {
        list.shown()
        onDispose { }
    }
    val live = list.find(environmentId, id)
    LaunchedEffect(model, if (live?.isOver == true) live.status else list.version) { model.load(if (model.detail.here == null) 0 else 400) }
    val r = live ?: model.detail.here?.run
    Page(
        theme, r?.workflow ?: "Run", onBack, busy = model.detail.here == null,
        end = if (r == null || r.isOver) null else { { IconButton(theme, Icons.Close, "Cancel the run") { overlays.confirm("Cancel this run?", "Its agents stop, and it cannot go on afterwards.", "Cancel the run") { list.cancel(r) } } } },
    ) {
        if (r != null) item("head") {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
                Text(r.title, Type.titleM, theme.text.primary)
                Text(listOf(r.words, "started ${ago(r.startedAt)}", r.endedAt?.let { "ended ${ago(it)}" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "), Type.labelM, theme.text.tertiary)
                if (r.detail.isNotEmpty() && r.status != "paused") Text(r.detail, Type.bodyM, theme.text.secondary)
            }
        }
        if (r != null && r.status == "paused") item("paused") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(14.dp), Arrangement.spacedBy(10.dp)) {
                Text(r.detail.ifEmpty { "A step failed." }, Type.bodyM, theme.text.primary)
                val next = when {
                    r.retired -> "It cannot go on until this version of its workflow is there again."
                    r.resumesAt == null -> "It waits for you."
                    else -> localDateTime(r.resumesAt)?.let { "It retries automatically on $it." } ?: "It retries automatically."
                }
                Text(next, Type.labelM, theme.text.tertiary)
                if (!r.retired) Button(theme, "Go on now", Modifier.fillMaxWidth(), ButtonKind.Primary) { list.resume(r) }
            }
        }
        // Once the steps are read, a question sits under the step that asks it.
        if (r != null && model.detail.here == null) items(list.asksOf(r, null), { "a" + it.key }) { AskCard(theme, list, overlays, host, it, r) }
        r?.subject?.let { s -> item("subject") { CardGroup(theme, Modifier.padding(top = 6.dp)) { SubjectRow(theme, s, "About", host, environmentId) } } }
        loaded(theme, model.detail, { model.load() }) { d ->
            val run = r ?: d.run
            val asks = list.asksOf(run, d)
            val rows = flowOf(run, d, list.children(d.run, d))
            if (rows.isNotEmpty() || asks.isNotEmpty() || run.isOver) item("steps") { SectionHeader(theme, "Steps", place = HeaderPlace.Group) }
            flow(theme, rows, run, list, overlays, host, environmentId, asks)
            val result = lines(d.run.result)
            if (result.isNotEmpty()) item("result") {
                SectionHeader(theme, "Result", place = HeaderPlace.Group)
                PageWords(theme, result.joinToString("\n"))
            }
            if (d.references.isNotEmpty()) item("refs") {
                SectionHeader(theme, "Touched", place = HeaderPlace.Group)
                CardGroup(theme) { d.references.forEachIndexed { i, ref -> SubjectRow(theme, ref.subject, ref.state, host, environmentId, i > 0) } }
            }
        }
    }
}

@Composable
private fun SubjectRow(theme: Theme, s: Subject, about: String, host: WorkflowHost, environmentId: String, line: Boolean = false) = ListRow(
    theme, s.title.ifEmpty { s.key }, if (line) Modifier.divider(theme, 48.dp) else Modifier,
    when (s.kind) {
        "issue" -> Icons.Issue
        "pullRequest" -> Icons.PullRequest
        "thread" -> Icons.Thought
        else -> Icons.Link
    },
    listOf(about, s.url).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }, { host.subject(environmentId, s) },
) { OpensEnd(theme) }
