package dev.terncode.feature.tasks

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.TextField
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.time.ZoneId

/** What the pages need of the app. */
interface TaskHost {
    fun projects(environmentId: String): List<TaskProject>
    fun models(environmentId: String): List<TaskModel>
    /** What a new task of the project starts with; [projectId] empty: none is chosen yet. */
    fun defaultModel(environmentId: String, projectId: String): TaskModel?

    /** Id and title. */
    fun threads(environmentId: String, projectId: String): List<Pair<String, String>>
    suspend fun branches(environmentId: String, projectId: String): List<String>

    /** The branch a worktree starts from when none was chosen. */
    suspend fun defaultBranch(environmentId: String, projectId: String): String
    fun openThread(environmentId: String, id: String)
    fun edit(environmentId: String, id: String)
    fun copy(text: String)
}

@Composable
fun TasksPage(theme: Theme, model: Tasks, overlays: Overlays, host: TaskHost, onBack: () -> Unit) {
    val all = model.all
    Page(theme, "Scheduled tasks", onBack, busy = !model.isKnown, end = { if (model.online.isNotEmpty()) IconButton(theme, Icons.Plus, "New task") { host.edit(model.online.first().environmentId, "") } }) {
        if (model.trouble.isNotEmpty()) item("trouble") { PageWords(theme, model.trouble) }
        if (all.isEmpty() && model.isKnown) item("none") { PageWords(theme, "No scheduled tasks. One runs a prompt at a time you choose, again and again, or when a webhook is called.") }
        if (all.isEmpty() && model.isKnown && model.online.isNotEmpty()) item("examples") {
            SectionHeader(theme, "Start from an example", place = HeaderPlace.Group)
            CardGroup(theme) {
                TaskExample.entries.forEachIndexed { i, e ->
                    ListRow(theme, e.title, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = "${e.prompt}\n${e.badge}", onClick = { host.edit(model.online.first().environmentId, e.route) }) { OpensEnd(theme) }
                }
            }
        }
        items(all, { it.environmentId + it.id }) { t -> TaskRow(theme, model, overlays, host, t) }
    }
}

@Composable
private fun TaskRow(theme: Theme, model: Tasks, overlays: Overlays, host: TaskHost, t: Task) {
    val failed = t.lastStatus == "failed"
    ListRow(
        theme, t.title, icon = if (t.schedule is Schedule.Webhook) Icons.Globe else if (t.schedule is Schedule.Every) Icons.Refresh else Icons.Calendar,
        sub = if (failed && t.lastError.isNotEmpty()) "Failed: ${t.lastError}" else t.line(model.zone(t.environmentId)), onClick = { host.edit(t.environmentId, t.id) },
    ) {
        Toggle(theme, t.on, "${t.title} on", under = theme.bg.base) { model.setOn(t, it) }
        IconButton(theme, Icons.More, "More about ${t.title}") { menu(model, overlays, host, t) }
    }
}

private fun menu(model: Tasks, overlays: Overlays, host: TaskHost, t: Task, deleted: () -> Unit = {}) {
    val all = buildList<Choice<() -> Unit>> {
        if (t.schedule !is Schedule.Webhook) add(Choice({ model.runNow(t) }, "Run now", null, Icons.Bolt))
        t.threadId?.let { id -> add(Choice({ host.openThread(t.environmentId, id) }, "Open its thread", null, Icons.Thought)) }
        if (t.webhookUrl.isNotEmpty() || t.webhookPath.isNotEmpty()) {
            add(Choice({ host.copy(t.webhookUrl.ifEmpty { t.webhookPath }) }, "Copy its address", t.webhookUrl.ifEmpty { t.webhookPath }, Icons.Copy))
            add(Choice({ overlays.confirm("A new address?", "The old one stops working at once.", "Make a new one") { model.rotate(t) } }, "New address", null, Icons.Refresh))
            add(Choice({ overlays.openSheet("Requests") { Deliveries(overlays.theme, model, overlays, t) } }, "Requests that came", null, Icons.Globe))
        }
        add(Choice({ overlays.confirm("Delete ${t.title}?", if (t.threadId != null) "Its thread stays." else "It will not run any more.", "Delete") { model.delete(t, deleted) } }, "Delete", null, Icons.Trash, danger = true))
    }
    overlays.choose(t.title, all, find = false) { it() }
}

@Composable
private fun Deliveries(theme: Theme, model: Tasks, overlays: Overlays, t: Task) {
    val list by produceState<List<Delivery>?>(null, t.id) { value = model.deliveries(t) }
    Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
        SectionHeader(theme, "Requests", place = HeaderPlace.Sheet)
        val all = list ?: return@Column PageWords(theme, "Loading…")
        if (all.isEmpty()) PageWords(theme, "None yet.")
        for (d in all.take(30)) ListRow(
            theme, outcome(d.outcome), sub = listOfNotNull(d.at?.let { whenWords(it, ZoneId.systemDefault()) }, d.method, "${d.bytes} B", d.error.ifEmpty { null }).joinToString(" · "),
            onClick = { overlays.openSheet("Request") { OneDelivery(theme, model, t, d) } },
        ) { OpensEnd(theme) }
    }
}

@Composable
private fun OneDelivery(theme: Theme, model: Tasks, t: Task, d: Delivery) {
    val one by produceState<kotlinx.serialization.json.JsonObject?>(null, d.id) { value = model.delivery(t, d.id) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).padding(bottom = 24.dp), Arrangement.spacedBy(6.dp)) {
        SectionHeader(theme, outcome(d.outcome), place = HeaderPlace.Sheet)
        val o = one ?: return@Column PageWords(theme, "Loading…")
        val prompt = o.words("renderedPrompt")
        if (prompt.isNotEmpty()) PageWords(theme, prompt)
        Text(o.words("body").take(4_000), Type.codeS, theme.text.secondary, Modifier.padding(horizontal = 16.dp))
    }
}

private fun outcome(code: String) = when (code) {
    "accepted" -> "Ran"
    "dispatch_failed" -> "Could not be run"
    "duplicate" -> "Came before"
    "coalesced" -> "Joined with another"
    "rejected_signature" -> "Wrong signature"
    "disabled" -> "The task was paused"
    "rate_limited" -> "Too many at once"
    "expired" -> "Too old"
    "filtered" -> "Filtered out"
    else -> code.replace('_', ' ')
}

@Composable
fun TaskPage(theme: Theme, model: Tasks, environmentId: String, id: String, overlays: Overlays, host: TaskHost, onBack: () -> Unit) {
    val context = LocalContext.current
    // The first that is there: what the machine says later does not undo what is being edited.
    val isKnown = model.knows(environmentId)
    val example = remember(id) { TaskExample.of(id) }
    val isNew = id.isEmpty() || example != null
    val before = remember(id, isKnown) { if (isNew) null else model.find(environmentId, id) }
    if (!isNew && before == null) return Page(theme, "Task", onBack, busy = !isKnown) { item { PageWords(theme, if (isKnown) "This task is not there any more." else "Loading…") } }
    var d by remember(before) {
        mutableStateOf(before?.let { b -> TaskDraft.of(b).let { draft -> draft.copy(model = host.models(environmentId).firstOrNull { it.instanceId == b.instanceId && it.model == b.model } ?: draft.model) } } ?: host.projects(environmentId).singleOrNull()?.id.orEmpty().let { only -> TaskDraft(environmentId, projectId = only, model = host.defaultModel(environmentId, only)) }.let { new -> if (example == null) new else new.copy(title = example.title, prompt = example.prompt, schedule = example.schedule) })
    }
    // T3 `modelSelectionIsExplicit`: a model the user chose, or a task that is there has, stays when the project changes.
    var isOwnModel by remember(before) { mutableStateOf(before != null) }
    // T3 SettingsScheduledTasksRouteScreen: leaving with changes asks first; while it saves it waits.
    val start = remember(before) { d }
    val leave = {
        when {
            model.saving -> overlays.toast("Wait for the task to finish saving before leaving.")
            d != start -> overlays.confirm("Discard changes?", "Your unsaved changes will be lost.", "Discard changes") { onBack() }
            else -> onBack()
        }
    }
    BackHandler { leave() }
    val title = rememberTextFieldState(d.title)
    val prompt = rememberTextFieldState(d.prompt)
    val gate = rememberTextFieldState(d.gate)
    // What was set for one kind of time is there again when it is chosen again.
    val kept = remember(before) { HashMap<Int, Schedule>() }
    LaunchedEffect(gate) { snapshotFlow { gate.text.toString() }.collect { d = d.copy(gate = it) } }
    LaunchedEffect(title) { snapshotFlow { title.text.toString() }.collect { d = d.copy(title = it) } }
    LaunchedEffect(prompt) { snapshotFlow { prompt.text.toString() }.collect { d = d.copy(prompt = it) } }
    val zone = model.zone(d.environmentId)
    val config = model.machine(d.environmentId)?.config?.collectAsState()?.value
    val capabilities = config.at("environment", "capabilities")
    // No branch chosen: the project's own is asked for, and nothing is saved before it is known.
    val isOpenBase = (d.work as? WorkIn.Worktree)?.base?.isBlank() == true && d.projectId.isNotEmpty()
    val base by produceState<String?>(null, d.environmentId, d.projectId, isOpenBase) {
        value = null
        if (isOpenBase) value = host.defaultBranch(d.environmentId, d.projectId)
    }
    val ready = (d.work as? WorkIn.Worktree)?.takeIf { isOpenBase }?.let { w -> d.copy(work = w.copy(base = base ?: "…")) } ?: d
    val isWaiting = isOpenBase && base == null
    val project = host.projects(d.environmentId).firstOrNull { it.id == d.projectId }
    Page(
        theme, if (before == null) "New task" else "Task", leave, busy = model.saving,
        end = if (before == null) null else { { IconButton(theme, Icons.More, "More") { menu(model, overlays, host, before, onBack) } } },
        foot = {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
                val missing = ready.missing
                if (missing != null && (d.title.isNotBlank() || d.prompt.isNotBlank())) Text(missing, Type.labelM, theme.text.secondary)
                Button(theme, if (before == null) "Create" else "Save", Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = missing == null && !isWaiting && !model.saving) {
                    model.save(ready) { saved ->
                        overlays.toast(if (before == null) "The task is there" else "Saved")
                        onBack()
                        if (before == null && saved?.schedule is Schedule.Webhook) host.edit(saved.environmentId, saved.id)
                    }
                }
            }
        },
    ) {
        item("words") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
                TextField(theme, title, "Name")
                TextArea(theme, prompt, "What should the agent do each time?")
            }
        }
        item("who") {
            CardGroup(theme, Modifier.padding(top = 6.dp)) {
                if (before == null && model.online.size > 1) ListRow(theme, "Machine", onClick = {
                    overlays.choose("Machine", model.online.map { Choice(it.environmentId, it.name, icon = Icons.Laptop, selected = it.environmentId == d.environmentId) }) {
                        val only = host.projects(it).singleOrNull()?.id.orEmpty()
                        if (it != d.environmentId) isOwnModel = false
                        if (it != d.environmentId) d = d.copy(environmentId = it, projectId = only, model = host.defaultModel(it, only), threadId = null, work = WorkIn.Worktree(""), send = SendMode.Queue, gate = "")
                    }
                }) { OpensEnd(theme, model.machine(d.environmentId)?.name) }
                ListRow(theme, "Project", Modifier.divider(theme, 16.dp), onClick = {
                    overlays.choose("Project", host.projects(d.environmentId).map { Choice(it.id, it.name, icon = Icons.Folder, selected = it.id == d.projectId, mark = it.mark) }) {
                        if (it != d.projectId) d = d.inProject(it).let { next -> if (isOwnModel) next else next.copy(model = host.defaultModel(d.environmentId, it)) }
                    }
                }) { OpensEnd(theme, project?.name ?: "Choose") }
                // Runs in a thread that is there use the model it has.
                if (d.threadId != null) ListRow(theme, "Model", Modifier.divider(theme, 16.dp), sub = "The one its thread uses")
                else ListRow(theme, "Model", Modifier.divider(theme, 16.dp), onClick = {
                    overlays.choose("Model", host.models(d.environmentId).map { Choice(it, it.name, it.about, selected = it == d.model) }) {
                        isOwnModel = true
                        d = d.copy(model = it)
                    }
                }) { OpensEnd(theme, d.model?.name ?: "Choose") }
                ListRow(theme, "Runs go to", Modifier.divider(theme, 16.dp), onClick = {
                    overlays.choose("Runs go to", ThreadMode.entries.map { Choice(it, it.title, it.about, selected = it == d.mode) }) { d = d.inMode(it) }
                }) { OpensEnd(theme, d.mode.title) }
                if (d.mode != ThreadMode.New) ListRow(theme, "Thread", Modifier.divider(theme, 16.dp), onClick = {
                    val threads = listOf(Choice<String?>(null, "The first run starts it", selected = d.threadId == null)) + host.threads(d.environmentId, d.projectId).map { (tid, name) -> Choice<String?>(tid, name.trim().ifEmpty { "Untitled thread" }, icon = Icons.Thought, selected = tid == d.threadId) }
                    // T3 ScheduledTaskThreadPickerRouteScreen: the search is always there.
                    overlays.choose("Thread", threads, find = true) { d = if (it == null) d.unbound() else d.copy(threadId = it) }
                }) { OpensEnd(theme, d.threadId?.let { t -> host.threads(d.environmentId, d.projectId).firstOrNull { it.first == t }?.second ?: "Chosen" } ?: "The first run starts it") }
                if (d.mode == ThreadMode.Continue && capabilities.flag("scheduledTaskSendMode")) ListRow(theme, "Delivery", Modifier.divider(theme, 16.dp), sub = d.send.about, onClick = {
                    overlays.choose("Delivery", SendMode.entries.map { Choice(it, it.title, it.about, selected = it == d.send) }) { d = d.copy(send = it) }
                }) { OpensEnd(theme, d.send.title) }
                ListRow(theme, "Works in", Modifier.divider(theme, 16.dp), onClick = { workIn(overlays, host, d) { d = d.copy(work = it) } }) {
                    OpensEnd(theme, when (val w = d.work) {
                        WorkIn.Project -> "The project's folder"
                        is WorkIn.Worktree -> if (w.base.isBlank()) base?.let { "A worktree from $it" } ?: "A worktree" else "A worktree from ${w.base}"
                        is WorkIn.Existing -> w.path.substringAfterLast('/').substringAfterLast('\\')
                    })
                }
            }
        }
        schedule(theme, d, zone, context, overlays, kept) {
            if (it is Schedule.Webhook && d.schedule !is Schedule.Webhook && prompt.text.isBlank()) prompt.setTextAndPlaceCursorAtEnd(WEBHOOK_PROMPT)
            d = d.copy(schedule = it)
        }
        if (d.schedule !is Schedule.Webhook && capabilities.flag("scheduledTaskGateScripts")) item("gate") {
            Column(Modifier.padding(horizontal = 16.dp).padding(top = 14.dp), Arrangement.spacedBy(6.dp)) {
                TextField(theme, gate, "Gate script (optional)")
                val example = if (config.at("environment", "platform").words("os") == "windows") "git status --porcelain | findstr ." else "test -n \"\$(git status --porcelain)\""
                Text("Runs before each scheduled run. The agent starts only if it exits 0. Such as: $example", Type.labelM, theme.text.secondary)
            }
        }
        item("on") {
            CardGroup(theme, Modifier.padding(top = 14.dp)) { ListRow(theme, "On", sub = "Paused tasks stay, and do not run") { Toggle(theme, d.on, "On") { d = d.copy(on = it) } } }
        }
        if (before != null) item("last") {
            val lines = listOfNotNull(
                before.lastRun?.let { "Last run ${whenWords(it, zone)}" + (if (before.lastStatus == "failed") ": failed. ${before.lastError}" else if (before.lastStatus == "running") ", running" else "") },
                if (before.runs == 1) "1 run so far" else "${before.runs} runs so far", before.webhookUrl.ifEmpty { before.webhookPath }.ifEmpty { null },
            )
            PageWords(theme, lines.joinToString("\n"))
        }
    }
}

private fun workIn(overlays: Overlays, host: TaskHost, d: TaskDraft, done: (WorkIn) -> Unit) {
    val all = listOf(
        Choice(0, "The project's folder", "As it is", Icons.Folder, d.work == WorkIn.Project),
        Choice(1, "A new worktree each time", "From a branch", Icons.Fork, d.work is WorkIn.Worktree),
        Choice(2, "A folder you name", "A worktree that is there", Icons.Pencil, d.work is WorkIn.Existing),
    )
    overlays.choose("Works in", all) { pick ->
        when (pick) {
            0 -> done(WorkIn.Project)
            1 -> overlays.launch {
                val fromOrigin = (d.work as? WorkIn.Worktree)?.fromOrigin ?: true
                val branches = host.branches(d.environmentId, d.projectId)
                if (branches.isEmpty()) overlays.ask("Worktree", "Branch to start from", "Use", (d.work as? WorkIn.Worktree)?.base ?: "main") { done(WorkIn.Worktree(it, fromOrigin)) }
                else overlays.choose("Start from", branches.map { Choice(it, it, icon = Icons.Branch) }) { done(WorkIn.Worktree(it, fromOrigin)) }
            }
            else -> overlays.ask("Folder", "Its whole path on the machine", "Use", (d.work as? WorkIn.Existing)?.path.orEmpty(), exact = true) { done(WorkIn.Existing(it)) }
        }
    }
}
