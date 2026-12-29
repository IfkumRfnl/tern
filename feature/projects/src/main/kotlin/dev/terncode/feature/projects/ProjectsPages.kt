package dev.terncode.feature.projects

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.Icon
import dev.terncode.design.project.ProjectBadge
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.asText
import dev.terncode.calls.get
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

@Composable
fun ProjectsPage(theme: Theme, model: Projects, onAdd: () -> Unit, onOpen: (Project) -> Unit, onBack: () -> Unit) {
    val all by model.all.collectAsState()
    Page(theme, "Projects", onBack, end = { IconButton(theme, Icons.Plus, "Add a project", onClick = onAdd) }) {
        clones(theme, model)
        val shown = all.filter { !it.archived }.sortedWith(compareBy({ !it.pinned }, { it.title.lowercase() }))
        if (all.isEmpty()) item("none") { PageWords(theme, "No projects yet. Add one with the plus.") }
        items(shown, { it.environmentId + it.id }) { OneRow(theme, model, it, onOpen) }
        val archived = all.filter { it.archived }.sortedBy { it.title.lowercase() }
        if (archived.isNotEmpty()) {
            item("archived") { SectionHeader(theme, "Archived", count = archived.size.toString()) }
            items(archived, { it.environmentId + it.id }) { OneRow(theme, model, it, onOpen) }
        }
    }
}

@Composable
private fun OneRow(theme: Theme, model: Projects, p: Project, onOpen: (Project) -> Unit) = ListRow(
    theme, p.title, icon = if (p.pinned) Icons.Pin else Icons.Folder,
    sub = listOf(model.machine(p.environmentId)?.name.orEmpty(), p.folder).filter { it.isNotEmpty() }.joinToString(" · "), onClick = { onOpen(p) },
    lead = p.mark?.let { mark -> { ProjectBadge(mark, 24.dp, ink = theme.text.primary) } },
) {
    if (p.pinned && p.mark != null) Icon(Icons.Pin, theme.text.tertiary, size = 16.dp)
    OpensEnd(theme)
}

private fun LazyListScope.clones(theme: Theme, model: Projects) {
    items(model.clones, { "clone" + it.environmentId + it.projectId }) { c ->
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(6.dp)) {
            Text(if (c.hasFailed) "${c.name} was not cloned" else "Cloning ${c.name}", Type.bodyM, theme.text.primary)
            Text(if (c.hasFailed) c.error else c.line, Type.labelM, if (c.hasFailed) theme.status.dangerText else theme.text.secondary, maxLines = 6)
            if (c.hasFailed) Button(theme, "Try again", small = true) { model.retry(c) } else Button(theme, "Stop", small = true) { model.cancel(c) }
        }
    }
}

private sealed interface Way {
    data object New : Way
    data object Folder : Way
    class Address(val host: SourceHost?) : Way
    class Into(val address: String, val name: String) : Way
}

/** [start]: the machine it begins with. */
@Composable
fun AddProjectPage(theme: Theme, model: Projects, overlays: Overlays, start: String, onAdded: (Project) -> Unit, onBack: () -> Unit) {
    // T3 AddProjectScreen: the one asked for, else the first by name; pins order the picker, not this.
    var m by remember { mutableStateOf(model.online.firstOrNull { it.environmentId == start } ?: model.online.minWithOrNull(compareBy({ it.name.lowercase() }, { it.environmentId }))) }
    var way by remember { mutableStateOf<Way?>(null) }
    LaunchedEffect(way) { model.forget() }
    val at = m ?: return Page(theme, "Add a project", onBack) { item { PageWords(theme, "No machine is connected.") } }
    val back = { if (way == null) onBack() else way = null }
    BackHandler(way != null) { way = null }
    when (val w = way) {
        null -> Ways(theme, model, at, overlays, { m = it }, { way = it }, onBack)
        Way.New -> NewPage(theme, model, at, onAdded, back)
        Way.Folder -> FolderPage(theme, model, at, "Choose a folder", "Add this folder", "", back) { model.add(at, it, onAdded) }
        is Way.Address -> AddressPage(theme, model, at, w.host, back) { address, name -> way = Way.Into(address, name) }
        is Way.Into -> FolderPage(theme, model, at, "Clone into", "Clone", folderOf(w.name), back) { model.clone(at, w.address, it, onAdded) }
    }
}

@Composable
private fun Ways(theme: Theme, model: Projects, m: MachineCalls, overlays: Overlays, onMachine: (MachineCalls) -> Unit, onWay: (Way) -> Unit, onBack: () -> Unit) {
    val hosts by produceState<List<SourceHost>?>(null, m) { value = model.hosts(m) }
    Page(theme, "Add a project", onBack, busy = hosts == null) {
        if (model.online.size > 1) item("machine") {
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Chip(theme, m.name, icon = Icons.Laptop) { overlays.choose("Machine", model.online.map { Choice(it, it.name, icon = Icons.Laptop, selected = it === m) }) { onMachine(it) } }
            }
        }
        item("own") {
            CardGroup(theme, Modifier.padding(top = 6.dp)) {
                val isNew = model.newRoot(m).isNotEmpty()
                if (isNew) ListRow(theme, "New project", icon = Icons.Plus, sub = "A new repository, by its name", onClick = { onWay(Way.New) }) { OpensEnd(theme) }
                ListRow(theme, "Folder on ${m.name}", if (isNew) Modifier.divider(theme, 48.dp) else Modifier, Icons.Folder, "One that is there already", { onWay(Way.Folder) }) { OpensEnd(theme) }
            }
        }
        item("clone") {
            SectionHeader(theme, "Clone", place = HeaderPlace.Group)
            CardGroup(theme) {
                ListRow(theme, "Git address", icon = Icons.Link, sub = "https or ssh", onClick = { onWay(Way.Address(null)) }) { OpensEnd(theme) }
                for (h in hosts.orEmpty()) ListRow(theme, h.label, Modifier.divider(theme, 48.dp), Icons.Branch, h.account.ifEmpty { "Signed in there" }, { onWay(Way.Address(h)) }) { OpensEnd(theme) }
            }
        }
    }
}

@Composable
private fun Foot(theme: Theme, text: String, on: Boolean, onClick: () -> Unit) =
    Button(theme, text, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), ButtonKind.Primary, enabled = on, onClick = onClick)

@Composable
private fun NewPage(theme: Theme, model: Projects, m: MachineCalls, onAdded: (Project) -> Unit, onBack: () -> Unit) {
    val name = rememberTextFieldState()
    val hosts by produceState(emptyList<SourceHost>(), m) { value = model.hosts(m) }
    var host by remember { mutableStateOf<SourceHost?>(null) }
    val given = name.text.toString().trim()
    Page(theme, "New project", onBack, busy = model.busy, foot = { Foot(theme, "Create", given.isNotEmpty() && !model.busy) { model.create(m, given, host, onAdded) } }) {
        item("name") { TextField(theme, name, "Name", Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        item("where") { PageWords(theme, "Made in ${model.newRoot(m)} on ${m.name}.") }
        if (hosts.isNotEmpty()) item("hosts") {
            SectionHeader(theme, "Private repository", place = HeaderPlace.Group)
            CardGroup(theme) {
                hosts.forEachIndexed { i, h ->
                    ListRow(theme, "On ${h.label}", if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = h.account.ifEmpty { null }) { Toggle(theme, host == h, "On ${h.label}") { host = if (it) h else null } }
                }
            }
        }
        if (model.trouble.isNotEmpty()) item("trouble") { PageWords(theme, model.trouble, bad = true) }
    }
}

@Composable
private fun AddressPage(theme: Theme, model: Projects, m: MachineCalls, host: SourceHost?, onBack: () -> Unit, onFound: (String, String) -> Unit) {
    val text = rememberTextFieldState()
    val scope = rememberCoroutineScope()
    var looking by remember { mutableStateOf(false) }
    val given = text.text.toString().trim()
    val may = given.isNotEmpty() && !looking && (host != null || folderOf(given).isNotEmpty())
    fun go() {
        if (host == null) return cloneAddress(given).let { onFound(it, it) }
        scope.launch {
            looking = true
            model.lookUp(m, host, given)?.let { onFound(it.first, it.second) }
            looking = false
        }
    }
    Page(theme, host?.label ?: "Git address", onBack, busy = looking, foot = { Foot(theme, "Next", may, ::go) }) {
        item("field") { TextField(theme, text, if (host == null) "https://…, git@… or owner/name" else "owner/repository", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), onDone = { if (may) go() }) }
        if (model.trouble.isNotEmpty()) item("trouble") { PageWords(theme, model.trouble, bad = true) }
    }
}

/** Goes through the folders of a machine. [leaf]: the folder that is made in the chosen one. */
@Composable
private fun FolderPage(theme: Theme, model: Projects, m: MachineCalls, title: String, action: String, leaf: String, onBack: () -> Unit, onDone: (String) -> Unit) {
    val path = rememberTextFieldState(model.base(m))
    var listing by remember { mutableStateOf<Projects.Listing?>(null) }
    var reading by remember { mutableStateOf(true) }
    val typed = typedPath(path.text.toString())
    LaunchedEffect(typed) {
        reading = true
        delay(200)
        if (typed.isNotEmpty()) {
            val found = model.browse(m, typed)
            // Where new things would go may not be made yet.
            if (found.missing && listing == null && leaf.isEmpty() && typed != "~/") path.setTextAndPlaceCursorAtEnd("~/") else listing = found
        }
        reading = false
    }
    val here = listing
    val isFine = here != null && here.words.isEmpty()
    val target = join(if (here != null && isFine) here.parent else typed, leaf)
    Page(theme, title, onBack, busy = reading || model.busy, foot = {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
            Text(target, Type.labelM, theme.text.secondary, maxLines = 2)
            Button(theme, action, Modifier.fillMaxWidth(), ButtonKind.Primary, enabled = !model.busy && !reading && typed.isNotEmpty() && (isFine || (leaf.isNotEmpty() && here?.missing == true))) { onDone(target) }
        }
    }) {
        item("path") { TextField(theme, path, "Path", Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) }
        if (model.trouble.isNotEmpty()) item("trouble") { PageWords(theme, model.trouble, bad = true) }
        if (here == null) return@Page
        if (!isFine) {
            item("words") { PageWords(theme, if (here.missing && leaf.isNotEmpty()) "This folder is not there yet. Cloning makes it." else if (here.missing) "There is no such folder." else here.words) }
            parentOf(typed)?.let { up -> item("up") { ListRow(theme, "..", icon = Icons.Undo, onClick = { path.setTextAndPlaceCursorAtEnd(up) }) } }
            return@Page
        }
        val up = parentOf(here.parent)
        if (up != null) item("up") { ListRow(theme, "..", icon = Icons.Undo, onClick = { path.setTextAndPlaceCursorAtEnd(up) }) }
        items(here.folders, { it.second }) { (name, full) -> ListRow(theme, name, icon = Icons.Folder, onClick = { path.setTextAndPlaceCursorAtEnd(full) }) { OpensEnd(theme) } }
        if (here.folders.isEmpty()) item("none") { PageWords(theme, "No folders in here.") }
    }
}

/** What a project page opens. */
interface ProjectHost {
    fun newThread(p: Project)
    fun files(p: Project)
    fun git(p: Project)
    fun settings(p: Project)
}

@Composable
fun ProjectPage(theme: Theme, model: Projects, environmentId: String, id: String, overlays: Overlays, host: ProjectHost, onBack: () -> Unit) {
    val all by model.all.collectAsState()
    val p = all.firstOrNull { it.environmentId == environmentId && it.id == id } ?: return Page(theme, "Project", onBack) { item { PageWords(theme, "This project is not there any more.") } }
    val machine = model.machine(environmentId)
    Page(theme, p.title, onBack, busy = model.busy, foot = { Foot(theme, "New thread", true) { host.newThread(p) } }) {
        item("where") { PageWords(theme, listOf(machine?.name.orEmpty(), p.folder, p.repository).filter { it.isNotEmpty() }.joinToString("\n")) }
        if (model.trouble.isNotEmpty()) item("trouble") { PageWords(theme, model.trouble, bad = true) }
        item("open") {
            CardGroup(theme, Modifier.padding(top = 6.dp)) {
                ListRow(theme, "Files", icon = Icons.Folder, onClick = { host.files(p) }) { OpensEnd(theme) }
                ListRow(theme, "Git", Modifier.divider(theme, 48.dp), Icons.Branch, onClick = { host.git(p) }) { OpensEnd(theme) }
                ListRow(theme, "Settings for this project", Modifier.divider(theme, 48.dp), Icons.Gear, onClick = { host.settings(p) }) { OpensEnd(theme) }
            }
        }
        item("self") { Self(theme, model, p, overlays) }
        item("scripts") { Scripts(theme, model, p, overlays) }
        item("folders") { Folders(theme, model, p, overlays) }
        item("remove") {
            Button(theme, "Remove the project", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp), ButtonKind.Danger) {
                overlays.confirm("Remove ${p.title}?", "The project and its threads on ${machine?.name ?: "its machine"} are deleted. The files stay where they are.", "Remove") { model.remove(p, onBack) }
            }
        }
    }
}

@Composable
private fun Self(theme: Theme, model: Projects, p: Project, overlays: Overlays) {
    SectionHeader(theme, "Project", place = HeaderPlace.Group)
    CardGroup(theme) {
        ListRow(theme, "Name", onClick = { overlays.ask("Name", "Name", "Save", p.title) { t -> model.update(p) { put("title", t) } } }) { OpensEnd(theme, p.title) }
        ListRow(theme, "Icon", Modifier.divider(theme, 16.dp), sub = "An emoji, or what the folder has", onClick = {
            overlays.ask("Icon", "An emoji", "Save", about = "Left empty, the folder's own picture is shown.", mayBeEmpty = true) { model.setIcon(p, it.ifEmpty { null }) }
        }) { OpensEnd(theme, p.icon["emoji"].asText) }
        ListRow(theme, "Pinned", Modifier.divider(theme, 16.dp), sub = "First where projects are chosen") { Toggle(theme, p.pinned, "Pinned") { on -> model.update(p) { put("pinned", on) } } }
        ListRow(theme, "Archived", Modifier.divider(theme, 16.dp), sub = "Not offered; threads and files are kept") { Toggle(theme, p.archived, "Archived") { on -> model.update(p) { put("archived", on) } } }
    }
}

@Composable
private fun Scripts(theme: Theme, model: Projects, p: Project, overlays: Overlays) {
    fun save(list: List<JsonObject>) = model.update(p) { put("scripts", JsonArray(list)) }
    SectionHeader(theme, "Scripts", place = HeaderPlace.Group)
    CardGroup(theme) {
        p.scripts.forEachIndexed { i, raw ->
            val s = Script.of(raw)
            val notes = listOfNotNull("in new worktrees".takeIf { s.onCreate }, "when settling".takeIf { s.onSettle })
            ListRow(theme, s.name, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = if (notes.isEmpty()) s.command else "${s.command} · runs ${notes.joinToString(" and ")}", onClick = {
                overlays.openSheet(s.name) { sheet -> ScriptSheet(theme, sheet, s, { new -> save(p.scripts.map { if (it === raw) new.encode(raw) else it }) }) { save(p.scripts.filter { it !== raw }) } }
            }) { OpensEnd(theme) }
        }
        ListRow(theme, "Add a script", if (p.scripts.isNotEmpty()) Modifier.divider(theme, 48.dp) else Modifier, Icons.Plus, onClick = {
            overlays.openSheet("New script") { sheet -> ScriptSheet(theme, sheet, Script(UUID.randomUUID().toString(), "", "", "play", false, false, false, ""), { save(p.scripts + it.encode(null)) }, null) }
        })
    }
}

@Composable
private fun ScriptSheet(theme: Theme, sheet: SheetState, s: Script, onSave: (Script) -> Unit, onDelete: (() -> Unit)?) {
    val name = rememberTextFieldState(s.name)
    val command = rememberTextFieldState(s.command)
    val preview = rememberTextFieldState(s.preview)
    var onCreate by remember { mutableStateOf(s.onCreate) }
    var onSettle by remember { mutableStateOf(s.onSettle) }
    var stop by remember { mutableStateOf(s.stopOnSettle) }
    Column(Modifier.fillMaxWidth().sheetBottom(8.dp, keyboard = true)) {
        SheetHeader(theme, if (onDelete == null) "New script" else s.name)
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(10.dp)) {
            TextField(theme, name, "Name")
            TextField(theme, command, "Command")
            TextField(theme, preview, "Address of its preview, if it has one")
        }
        ListRow(theme, "Run in new worktrees") { Toggle(theme, onCreate, "Run in new worktrees") { onCreate = it } }
        ListRow(theme, "Run when a thread settles") { Toggle(theme, onSettle, "Run when a thread settles") { onSettle = it } }
        ListRow(theme, "Stop when a thread settles") { Toggle(theme, stop, "Stop when a thread settles") { stop = it } }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (onDelete != null) Button(theme, "Delete", Modifier.weight(1f), ButtonKind.Danger) {
                sheet.close()
                onDelete()
            }
            Button(theme, "Save", Modifier.weight(1f), ButtonKind.Primary, enabled = name.text.isNotBlank() && command.text.isNotBlank()) {
                sheet.close()
                onSave(s.copy(name = name.text.toString().trim(), command = command.text.toString().trim(), onCreate = onCreate, onSettle = onSettle, stopOnSettle = stop, preview = preview.text.toString().trim()))
            }
        }
    }
}

@Composable
private fun Folders(theme: Theme, model: Projects, p: Project, overlays: Overlays) {
    SectionHeader(theme, "Other folders", place = HeaderPlace.Group)
    CardGroup(theme) {
        p.folders.forEachIndexed { i, f ->
            ListRow(theme, f.name, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = f.path) {
                if (f.found) Text("Found", Type.labelM, theme.text.tertiary) else IconButton(theme, Icons.Close, "Take out") { model.update(p) { putJsonArray("untrackFolders") { add(JsonPrimitive(f.path)) } } }
            }
        }
        ListRow(theme, "Add a folder", if (p.folders.isNotEmpty()) Modifier.divider(theme, 48.dp) else Modifier, Icons.Plus, "Agents of this project may work there too", {
            overlays.ask("Folder", "Its whole path on the machine", "Add", exact = true) { path ->
                model.update(p) {
                    putJsonArray("trackFolders") {
                        add(buildJsonObject {
                            put("path", path)
                            put("name", lastOf(path).ifEmpty { path }.take(128))
                        })
                    }
                }
            }
        })
    }
}
