package dev.terncode.feature.pulls

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.divider
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Loaded
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.page.here
import dev.terncode.design.page.loaded
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.ago
import dev.terncode.feature.prose.Prose
import dev.terncode.feature.prose.ProsePictures
import dev.terncode.feature.review.FileFilter
import kotlinx.serialization.json.put

/** What the page needs of the app. */
interface PullHost {
    fun back()
    fun link(address: String)
    fun copy(text: String)
    fun share(url: String) = Unit
    fun thread(id: String)
    fun changes()

    /** A tour of it. Null where the machine writes none. */
    val guide: (() -> Unit)? get() = null
    fun other(key: PullKey)

    /** A run of a workflow. */
    fun run(run: WorkRun)

    /** What the host keeps of this revision, on a page of its own. */
    fun artifacts() = Unit

    /** The agent is asked to do [task] about it: in [thread], or in a new thread when null. */
    fun agent(pull: Pull, task: AgentTask, thread: LinkedThread?, filePath: String? = null)

    /** The machine can tell the agent of what becomes of a pull request. */
    val canWatch: Boolean get() = false

    /** Which changed files are shown, as last chosen. */
    fun filter(): FileFilter = FileFilter()

    /** What one of its commits changes. */
    fun commit(sha: String) = Unit

    /** The pictures of the people in it; null where none are fetched. */
    val avatars: PullAvatars? get() = null

    /** The pictures written in its text and comments (`![](https://…)`); null where none are fetched. */
    val pictures: ProsePictures? get() = null
}

@Composable
fun PullPage(theme: Theme, model: PullModel, overlays: Overlays, given: PullHost) {
    val p = model.pull.here
    val host = pageHost(given, p)
    val n = model.drafts.size
    fun leave(): Unit = if (model.drafts.isEmpty() || model.keepsDrafts) host.back() else overlays.confirm(if (n == 1) "Leave a comment unsent?" else "Leave $n comments unsent?", "Comments at lines are sent with your review. They go when you leave.", "Leave") { host.back() }
    BackHandler(n > 0 && !model.keepsDrafts) { leave() }
    // Only while it is seen.
    val life = LocalLifecycleOwner.current
    LaunchedEffect(model, life) { life.repeatOnLifecycle(Lifecycle.State.RESUMED) { model.watchChecks() } }
    var shows by remember(model) { mutableStateOf(anchoredFilter(model)) }
    val list = rememberAnchoredList(model)
    val online by model.calls.online.collectAsState()
    Page(
        theme, "${model.key.repository.substringAfterLast('/')} #${model.key.number}" + if (online) "" else " · Offline", ::leave, busy = model.busy || model.pull is Loaded.Waiting, list = list,
        end = { IconButton(theme, Icons.More, "More", size = 22.dp) { if (p != null) menu(model, p, overlays, host) else unreadMenu(model, overlays, host) } },
        foot = if (p == null) null else ({ Foot(theme, model, p, overlays, host) }),
    ) {
        model.first.summary?.takeIf { model.pull is Loaded.Waiting }?.let { s -> item("summary") { PullSummary(theme, s) } }
        loaded(theme, model.pull, { model.load() }) { pull -> overview(theme, model, pull, overlays, host, shows) { shows = it } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
private fun LazyListScope.overview(theme: Theme, model: PullModel, p: Pull, overlays: Overlays, host: PullHost, shows: ActivityFilter, show: (ActivityFilter) -> Unit) {
    item("head") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
            // As T3's: how it stands, then the title, who and when, and the branches, each copied by a tap.
            Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Icon(if (p.state == PullState.Merged) Icons.Merged else Icons.PullRequest, stateInk(theme, p.state), size = 16.dp)
                Text(p.state.words, Type.labelM, stateInk(theme, p.state))
                if (p.isPrivate) Text("Private", Type.labelM, theme.text.tertiary)
                Text("+${p.added}", Type.labelM, theme.status.success)
                Text("−${p.removed}", Type.labelM, theme.status.dangerText)
                Text(if (p.files == 1) "1 file" else "${p.files} files", Type.labelS, theme.text.tertiary, maxLines = 1)
            }
            Text(p.title, Type.titleL, theme.text.primary, Modifier.semantics { heading() })
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                PullAvatar(theme, host.avatars, p.author, p.avatar)
                Text(p.author.ifEmpty { "Unknown author" }, Type.labelM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
                if (p.updatedAt.isNotEmpty()) Text("Updated ${ago(p.updatedAt)}", Type.labelS, theme.text.tertiary, maxLines = 1)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(p.base, Type.codeS, theme.text.secondary, Modifier.clickable(onClickLabel = "Copy ${p.base}") { host.copy(p.base) })
                Text("←", Type.codeS, theme.text.tertiary)
                Text(p.head, Type.codeS, theme.text.secondary, Modifier.clickable(onClickLabel = "Copy ${p.head}") { host.copy(p.head) })
            }
            if (p.labels.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { for ((name, hex) in p.labels) Label(theme, name, hex) }
        }
    }
    item("status") { Status(theme, p) }
    item("access") { AppAccessNotice(theme, model, p, host) }
    if (!p.body.isEmpty) item("body") { Description(theme, model, p, host) }
    val act = model.activity.here
    if (p.canReact && act != null) item("reactions") { Reacts(theme, model.reactions.over("", act.reactions), Modifier.padding(horizontal = 20.dp)) { c, on -> model.react(null, c, on) } }
    item("changes") {
        Column {
            SectionHeader(theme, "Changes", place = HeaderPlace.Group)
            CardGroup(theme) { Column {
                ListRow(theme, if (p.files == 1) "1 file" else "${p.files} files", icon = Icons.File, sub = if (model.drafts.isEmpty()) model.kinds.ifEmpty { null } else "${model.drafts.size} comments not sent yet", onClick = if (p.canDiff) host::changes else null) {
                    OpensEnd(theme, "+${p.added} −${p.removed}")
                }
                if (p.artifactsUrl != null) ListRow(theme, "Artifacts", Modifier.divider(theme, 48.dp), Icons.Box, "What this revision was made into", onClick = host::artifacts) { OpensEnd(theme) }
                host.guide?.let { open -> ListRow(theme, "Review guide", Modifier.divider(theme, 48.dp), Icons.Plan, "A tour of the change", onClick = open) { OpensEnd(theme) } }
            } }
        }
    }
    if (model.stack.size > 1) item("stack") {
        Column {
            SectionHeader(theme, "Stack", count = model.stack.size.toString(), place = HeaderPlace.Group)
            CardGroup(theme) {
                Column {
                    model.stack.forEachIndexed { i, l ->
                        ListRow(theme, l.title.ifEmpty { "#${l.number}" }, if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.PullRequest, "#${l.number} · ${l.state.words}", onClick = if (l.here) null else ({ host.other(model.key.copy(number = l.number)) })) { if (l.here) Text("This one", Type.labelM, theme.accent.text) else OpensEnd(theme) }
                    }
                }
            }
        }
    }
    if (p.checks.isNotEmpty()) item("checks") { Checks(theme, p, model, overlays, host) }
    if (p.reviewers.isNotEmpty() || p.canRequest) item("reviewers") {
        Column {
            val sum = PullStatus.reviews(p.reviewers, model.activity.here)
            SectionHeader(theme, "Reviewers", count = sum.summary.count, place = HeaderPlace.Group)
            CardGroup(theme) {
                val said = sum.reviews.joinToString(" · ") { r -> r.author + " " + reviewWords(r) }
                val asked = p.reviewers.filter { name -> sum.reviews.none { it.author == name } }.joinToString()
                ListRow(theme, sum.summary.title, icon = Icons.User, sub = listOf(said, asked).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }, onClick = if (!p.canRequest) null else ({
                    askReviewers(model, overlays, p)
                })) { if (p.canRequest) OpensEnd(theme) }
            }
        }
    }
    if (model.runs.isNotEmpty()) item("runs") {
        Column {
            SectionHeader(theme, "Workflow runs", place = HeaderPlace.Group)
            CardGroup(theme) { Column { model.runs.forEachIndexed { i, r -> ListRow(theme, r.title, if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.Workflow, r.about, onClick = { host.run(r) }) { OpensEnd(theme) } } } }
        }
    }
    if (model.linked.isNotEmpty()) item("linked") {
        Column {
            SectionHeader(theme, if (model.linked.size == 1) "Linked thread" else "Linked threads", place = HeaderPlace.Group)
            CardGroup(theme) { Column { model.linked.forEachIndexed { i, t -> ListRow(theme, t.title.ifEmpty { "Thread" }, if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.Thought, if (t.settled) "Settled" else null, onClick = { host.thread(t.id) }) { OpensEnd(theme) } } } }
        }
    }
    item("talk") { SectionHeader(theme, "Conversation", place = HeaderPlace.Group) }
    loaded(theme, model.activity, { model.load() }) { a ->
        val (shown, hidden) = ActivityFilter.apply(a, shows, p.provider)
        item("filters") { ActivityFilters(theme, shows, hidden, overlays, show) }
        conversation(theme, model, p, shown, overlays, host, shows.newestFirst)
    }
}

private fun reviewWords(r: ReviewWord): String = when (r.state) {
    "APPROVED" -> if (r.outdated) "approved before the latest commit" else "approved"
    "CHANGES_REQUESTED" -> "asks for changes"
    else -> "commented"
}

@Composable
private fun Label(theme: Theme, name: String, hex: String) = Row(Modifier.surface(Color.Transparent, theme.stroke.subtle, 10.dp).padding(horizontal = 9.dp, vertical = 3.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    val ink = colourOf(hex)?.let { Color(it) } ?: theme.text.tertiary
    Spacer(Modifier.size(8.dp).drawBehind { drawCircle(ink) })
    Text(name, Type.labelS, theme.text.secondary)
}

/** What stands in the way of merging it, in one or two lines. */
@Composable
private fun Status(theme: Theme, p: Pull) {
    if (p.state == PullState.Merged) return PageWords(theme, if (p.mergedBy.isEmpty()) "Merged into ${p.base}." else "${p.mergedBy} merged it into ${p.base}.")
    if (p.state == PullState.Closed) return PageWords(theme, "Closed without merging.")
    val words = listOfNotNull(
        if (p.mergeability == "conflicting") "It has conflicts with ${p.base}." else null,
        if (p.behindBy > 0) "Its branch is behind ${p.base}." else null,
        p.queue?.let { "${it.words}." } ?: if (p.autoMerge == true) "It merges by itself when it may." else null,
        if (p.workflowApprovals > 0) "Workflows wait for approval." else null,
        p.queueRemoval?.let { "The merge queue let go of it: $it" },
    )
    if (words.isNotEmpty()) PageWords(theme, words.joinToString(" "))
}

@Composable
private fun Checks(theme: Theme, p: Pull, model: PullModel, overlays: Overlays, host: PullHost) = Column {
    val sum = PullStatus.checks(p.checks)
    SectionHeader(theme, sum.title, count = sum.count, place = HeaderPlace.Group)
    CardGroup(theme) {
        Column {
            p.checks.forEachIndexed { i, c ->
                val ink = when (c.tone) {
                    CheckTone.Passed -> theme.status.success
                    CheckTone.Failed -> theme.status.dangerText
                    CheckTone.Running, CheckTone.Waiting -> theme.status.warning
                    CheckTone.Skipped -> theme.text.tertiary
                }
                val icon = when (c.tone) {
                    CheckTone.Passed -> Icons.Check
                    CheckTone.Failed -> Icons.Close
                    CheckTone.Running -> Icons.Clock
                    CheckTone.Waiting -> Icons.Warning
                    CheckTone.Skipped -> Icons.Dot
                }
                ListRow(theme, c.name, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, null, c.about.ifEmpty { null }, onClick = c.url?.let { u -> { host.link(u) } }) {
                    if (c.required) Text("Required", Type.labelS, theme.text.tertiary)
                    Icon(icon, ink, size = 18.dp)
                }
            }
            if (p.state != PullState.Merged && p.state != PullState.Closed && p.checks.any { it.tone == CheckTone.Failed }) {
                ListRow(theme, "Fix failing checks", Modifier.divider(theme, 48.dp), Icons.Check, "The agent reads the results and fixes them", onClick = { agentTask(model, p, AgentTask.Feedback, "Fix failing checks", overlays, host) }) { OpensEnd(theme) }
            }
            if (p.can("approve-workflows")) Button(theme, "Approve the workflows", Modifier.fillMaxWidth().padding(15.dp), small = true, enabled = !model.busy) {
                // T3 PullRequestStatusRows: asked first, as the workflows may have been changed by the pull request.
                overlays.confirm("Approve workflows", "Allow this pull request's workflows to run? Review the workflow changes first.", "Approve") { model.action("approve-workflows", "Approved") }
            }
            p.checksUrl?.let { u -> ListRow(theme, "Open checks on provider", Modifier.divider(theme, 48.dp), Icons.Link, onClick = { host.link(u) }) { OpensEnd(theme) } }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Reacts(theme: Theme, all: List<Reaction>, modifier: Modifier, onReact: (String, Boolean) -> Unit) = FlowRow(modifier, Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp)) {
    for (r in all) Chip(theme, "${r.sign} ${r.count}", tone = if (r.mine) ChipTone.Accent else ChipTone.Plain, start = 10.dp, end = 10.dp) { onReact(r.content, !r.mine) }
}

private fun LazyListScope.conversation(theme: Theme, model: PullModel, p: Pull, a: Activity, overlays: Overlays, host: PullHost, newestFirst: Boolean) {
    // By time, the conversations at lines with their first words.
    val all: List<Pair<String, Any>> = (a.comments.filter { !it.body.isEmpty || it.verdict.isNotEmpty() }.map { it.at to it } + a.talks.filter { it.comments.isNotEmpty() }.map { it.comments[0].at to it } + a.commits.map { it.at to it }).sortedBy { instantOf(it.first) }.let { if (newestFirst) it.asReversed() else it }
    if (all.isEmpty()) item("quiet") { PageWords(theme, "Nothing was said yet.") }
    items(all, { (_, it) -> when (it) { is Comment -> "c" + it.id; is Talk -> "t" + it.id; is Commit -> "o" + it.id; else -> it.hashCode().toString() } }) { (_, it) ->
        when (it) {
            is Comment -> CommentCard(theme, it, p, model, overlays, host)
            is Talk -> TalkCard(theme, it, p, model, overlays, host)
            is Commit -> Row(Modifier.tap(theme, label = "View commit ${it.id.take(7)}, ${it.title}") { host.commit(it.id) }.fillMaxWidth().padding(horizontal = 20.dp, vertical = 5.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Icon(Icons.Branch, theme.text.tertiary, size = 14.dp)
                Text(it.title, Type.labelM, theme.text.secondary, Modifier.weight(1f), maxLines = 1)
                Text(it.id.take(7), Type.codeS, theme.text.tertiary)
                Text(ago(it.at), Type.labelS, theme.text.tertiary)
            }
        }
    }
    if (a.isCut) item("cut") { PageWords(theme, "There is more on the host's page.") }
    if (p.canComment) item("say") { Row(Modifier.padding(16.dp)) { Button(theme, "Comment", Modifier.fillMaxWidth(), enabled = !model.busy) { overlays.write(model, host.avatars, Writing("Comment", "Your comment", "Comment", "comment", may = model.may { it.canComment }) { t, then -> model.comment(t, then) }) } } }
}

@Composable
private fun CommentCard(theme: Theme, c: Comment, p: Pull, model: PullModel, overlays: Overlays, host: PullHost) = Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(14.dp)) {
    Said(theme, c, p, model, overlays, host)
}

@Composable
internal fun Said(theme: Theme, c: Comment, p: Pull, model: PullModel, overlays: Overlays, host: PullHost) = Column {
    val shown = model.reactions.over(c.id, c.reactions)
    val canReact = p.canReactTo(c)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        PullAvatar(theme, host.avatars, c.author, c.avatar, 18.dp)
        // The name takes what the words after it leave, and is cut only when that is not enough.
        Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Text(c.author, Type.labelL, theme.text.primary, Modifier.weight(1f, fill = false), maxLines = 1)
            if (c.bot) Text("bot", Type.labelS, theme.text.tertiary)
            val verdict = when (c.verdict.lowercase().replace('_', '-')) {
                "approved" -> if (c.confirmed == false) "previously approved" to theme.text.tertiary else "approved" to theme.status.success
                "changes-requested" -> "asks for changes" to theme.status.warning
                "dismissed" -> (if (p.provider == "gitlab") "withdrew approval" else "dismissed") to theme.text.tertiary
                else -> null
            }
            if (verdict != null) Text(verdict.first, Type.labelM, verdict.second, maxLines = 1)
            Text(ago(c.at), Type.labelS, theme.text.tertiary)
        }
        if (canReact || c.canEdit && p.mayWrite) IconButton(theme, Icons.More, "More", size = 16.dp) {
            val edit = if (c.canEdit && p.mayWrite) listOf(Choice("edit", "Edit", icon = Icons.Pencil)) else emptyList()
            val react = if (canReact) Reactions.map { (k, sign) -> Choice(k, "$sign  ${k.replace('-', ' ')}", selected = shown.any { it.content == k && it.mine }) } else emptyList()
            overlays.choose("Comment", edit + listOf(Choice("copy", "Copy", icon = Icons.Copy)) + react, find = false) { what ->
                when (what) {
                    "edit" -> overlays.write(model, host.avatars, Writing("Edit comment", "Your comment", "Save", "edit" + c.id, c.raw) { t, then -> model.editComment(c, t, then) })
                    "copy" -> host.copy(c.raw)
                    else -> model.react(c.id, what, shown.none { it.content == what && it.mine })
                }
            }
        }
    }
    if (!c.body.isEmpty) Fold(theme, theme.bg.raised, Modifier.padding(top = 4.dp)) { Prose(theme, c.body, pictures = host.pictures, onLink = host::link) }
    if (shown.isNotEmpty()) Reacts(theme, shown, Modifier.padding(top = 8.dp)) { k, on -> if (canReact) model.react(c.id, k, on) }
}

/** A conversation at a line. */
@Composable
internal fun TalkCard(theme: Theme, t: Talk, p: Pull, model: PullModel, overlays: Overlays, host: PullHost, atLine: Boolean = false) = Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.subtle, Radius.card).padding(14.dp), Arrangement.spacedBy(8.dp)) {
    if (!atLine && t.path.isNotEmpty()) Text(t.path.substringAfterLast('/') + (if (t.line > 0) ":${t.line}" else ""), Type.codeS, theme.accent.text, Modifier.clickable(onClickLabel = "View file diff") { openFile(model, host, t.path) }, maxLines = 1)
    val about = listOfNotNull(if (t.resolved) "Resolved" else null, if (t.outdated) "Outdated" else null).joinToString(" · ")
    if (about.isNotEmpty()) Text(about, Type.labelS, theme.text.tertiary)
    for (c in t.comments) Said(theme, c, p, model, overlays, host)
    if (t.more > 0) Button(theme, "${t.more} more", small = true, enabled = !model.busy) { model.rest(t) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (p.canReply) Button(theme, "Reply", small = true, enabled = !model.busy) { overlays.write(model, host.avatars, Writing("Reply", "Your reply", "Reply", "reply" + t.id, may = model.may { it.canReply }) { w, then -> model.reply(t, w, then) }) }
        if (p.canResolve && t.canResolve) Button(theme, if (t.resolved) "Open again" else "Resolve", kind = ButtonKind.Quiet, small = true, enabled = !model.busy) { model.resolve(t, !t.resolved) }
    }
}

/** Merge where it can be merged; else a thread about it. */
@Composable
private fun Foot(theme: Theme, model: PullModel, p: Pull, overlays: Overlays, host: PullHost) = Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
    Button(theme, "Ask the agent", Modifier.weight(1f), icon = Icons.Compose) { agentMenu(model, p, overlays, host) }
    val canMerge = p.state == PullState.Open && (p.queue != null || p.allows("merge") && p.mergeMethods.isNotEmpty())
    when {
        canMerge -> MergeButton(theme, model, p, overlays, Modifier.weight(1f))
        p.state == PullState.Draft && p.allows("ready") -> Button(theme, "Ready", Modifier.weight(1f), ButtonKind.Primary, enabled = !model.busy) { model.action("ready", "Ready for review") }
        else -> Button(theme, "Browser", Modifier.weight(1f), icon = Icons.Globe) { host.link(p.url) }
    }
}

private fun menu(model: PullModel, p: Pull, overlays: Overlays, host: PullHost) {
    val all = ArrayList<Choice<() -> Unit>>()
    fun add(title: String, icon: dev.terncode.design.icons.IconShape? = null, run: () -> Unit) = all.add(Choice(run, title, icon = icon))
    add(p.openOn, Icons.Globe) { host.link(p.url) }
    add("Copy link", Icons.Link) { host.copy(p.url) }
    moreItems(model, p, overlays, host, ::add)
    add("Refresh", Icons.Refresh) { model.load(fresh = true) }
    editItems(model, p, overlays, host, ::add)
    if (p.canLabel) add("Labels", Icons.Tag) { pickLabels(model, overlays) }
    if (p.canReact) add("React", Icons.Star) { overlays.choose("React", Reactions.map { (k, s) -> Choice(k, "$s  ${k.replace('-', ' ')}") }) { k -> model.react(null, k, model.reactions.over("", model.activity.here?.reactions.orEmpty()).none { it.content == k && it.mine }) } }
    if (p.canReview.isNotEmpty()) add("Review", Icons.Check) { review(model, p, overlays, host) }
    if (p.can("update-branch")) add("Update the branch", Icons.ArrowDown) {
        if (p.updateMethods.size < 2) model.action("update-branch", "Updated") { put("updateMethod", p.updateMethods[0]) } else overlays.choose("Update by", p.updateMethods.map { Choice(it, if (it == "rebase") "Rebase" else "Merge commit") }) { m -> model.action("update-branch", "Updated") { put("updateMethod", m) } }
    }
    autoMergeItem(model, p, overlays)?.let(all::add)
    if (p.can("draft")) add("Make it a draft", Icons.Pencil) { model.action("draft", "A draft now") }
    if (p.can("revert")) add("Revert", Icons.Undo) { overlays.confirm("Revert it?", "The host makes a pull request that takes it back.", "Revert") { model.action("revert", "Reverting") } }
    if (p.can("delete-branch")) add("Delete the branch", Icons.Trash) { overlays.confirm("Delete ${p.head}?", "The branch goes from the host.", "Delete") { model.action("delete-branch", "Deleted") } }
    if (p.can("close")) add("Close", Icons.Close) { overlays.confirm("Close it?", "It is not merged. It can be opened again.", "Close") { model.action("close", "Closed") } }
    if (p.can("reopen")) add("Open again", Icons.Undo) { model.action("reopen", "Open again") }
    overlays.choose("#${p.key.number}", all, find = false) { it() }
}

internal fun review(model: PullModel, p: Pull, overlays: Overlays, host: PullHost, done: () -> Unit = {}) {
    val names = mapOf("comment" to "Comment", "approve" to "Approve", "request-changes" to "Ask for changes")
    val n = model.drafts.size
    val about = if (n == 0) "" else if (n == 1) "With 1 comment at a line." else "With $n comments at lines."
    overlays.choose("Review", p.canReview.map { Choice(it, names[it] ?: it, about.ifEmpty { null }) }) { verdict ->
        overlays.write(model, host.avatars, Writing(names[verdict] ?: verdict, "What you think", "Send", "review", about = about, mayBeEmpty = verdict == "approve" || n > 0, may = model.may { verdict in it.canReview }) { t, then ->
            model.submit(verdict, t) { no ->
                then(no)
                if (no == null) {
                    model.tell("Sent")
                    done()
                }
            }
        })
    }
}
