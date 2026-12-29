package dev.terncode.feature.composer.newthread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Avatar
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.press.tap
import dev.terncode.design.project.ProjectBadge
import dev.terncode.design.tokens.DarkTheme
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** What the new-thread screen does around its composer. */
@Stable
internal class NewThreadControl(private val source: NewThreadSource, private val overlays: Overlays) {
    var state by mutableStateOf(source.state.value)
        private set

    /** For the sheet, which is composed outside the screen. */
    var theme: Theme by mutableStateOf(DarkTheme)

    suspend fun follow() {
        source.state.collect { state = it }
    }

    private fun send(a: NewThreadAction) {
        source.dispatch(a)
        state = source.state.value
    }

    fun toggleTree() = send(NewThreadAction.SetWorktree(!state.worktree))

    /** A new worktree's branches come with T3's "Start from remote" switch above them. */
    fun branchMenu(at: Rect) {
        val remote = state.worktree && state.pull == null
        if (state.branches.size > MOST_IN_MENU) {
            val switch = listOfNotNull(if (remote) Choice(REMOTE, "Start from remote", if (state.fromRemote) "On" else "Off", Icons.Cloud, selected = state.fromRemote) else null)
            return overlays.choose(if (state.worktree) "Start from" else "Branch", switch + state.branches.map { Choice(it, it, icon = Icons.Branch, selected = it == state.base) }, find = true, empty = "No branch by that name") {
                send(if (it == REMOTE) NewThreadAction.SetFromRemote(!state.fromRemote) else NewThreadAction.SetBase(it))
            }
        }
        val items = state.branches.map { b ->
            MenuItem.Action(b, Icons.Branch, selected = b == state.base) { send(NewThreadAction.SetBase(b)) }
        }
        val switch = if (remote) listOf(MenuItem.Action("Start from remote", Icons.Cloud, selected = state.fromRemote) { send(NewThreadAction.SetFromRemote(!state.fromRemote)) }, MenuItem.Line) else emptyList()
        if (items.isNotEmpty()) overlays.openMenu(at, switch + items, MenuPlace(up = true))
    }

    fun openRepositories() {
        send(NewThreadAction.SetRepositories(null, again = true))
        overlays.openSheet("Repositories") { RepoSheet(theme, this) { send(NewThreadAction.SetRepositories(it)) } }
    }

    fun machineMenu(at: Rect) {
        val items = state.machines.map { m ->
            MenuItem.Action(m.name, m.icon.shape(), m.about, selected = m.id == state.project?.environmentId) { pickMachine(m) }
        }
        overlays.openMenu(at, items, MenuPlace(width = 240.dp))
    }

    private fun pickMachine(m: MachineChoice) {
        if (m.id == state.project?.environmentId) return
        val project = projectOn(state, m)
        when {
            project != null -> send(NewThreadAction.PickProject(project, moveFiles = true))
            !m.online -> overlays.toast("${m.name} is offline")
            else -> overlays.toast("No project on ${m.name}")
        }
    }

    fun openProjects() {
        lateinit var close: () -> Unit
        val sheet = overlays.openSheet("Project") {
            ProjectSheet(theme, this, {
                close()
                send(NewThreadAction.AddProject)
            }, {
                close()
                send(NewThreadAction.NoProject)
            }) {
                send(NewThreadAction.PickProject(it.ref, moveFiles = true))
                close()
            }
        }
        close = sheet::close
    }
}

private const val MOST_IN_MENU = 8
/** Not a branch name git allows: the "Start from remote" row of the branch list. */
private const val REMOTE = ":remote"
private val FindKeys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false)

/** `.nps`: the list, and the search at the thumb. */
@Composable
private fun ProjectSheet(theme: Theme, control: NewThreadControl, onAdd: () -> Unit, onNone: () -> Unit, onPick: (ProjectChoice) -> Unit) {
    val find = remember { TextFieldState() }
    val found = findProjects(control.state, find.text.toString())
    // 60% of the screen at most; the sheet's own limit comes first while the keyboard is up.
    val highest = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.6f).toDp() }
    Column {
        SheetHeader(theme, "Project") { IconButton(theme, Icons.Plus, "Add a project", onClick = onAdd) }
        if (found.isEmpty()) {
            Text("No project with that name", Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 16.dp, vertical = 20.dp))
        }
        LazyColumn(Modifier.weight(1f, fill = false).heightIn(max = highest)) {
            if (find.text.isEmpty()) item("none") { ListRow(theme, "No project", icon = Icons.Compose, sub = "A thread on its own", onClick = onNone) }
            items(found, key = { "${it.ref.environmentId} ${it.ref.projectId}" }) { p -> ProjectRow(theme, control.state, p, onPick) }
        }
        Box(Modifier.sheetBottom(14.dp, keyboard = true).padding(start = 14.dp, top = 8.dp, end = 14.dp)) {
            TextField(theme, find, "Find a project", icon = Icons.Search, keyboard = FindKeys)
        }
    }
}

@Composable
private fun ProjectRow(theme: Theme, state: NewThreadState, p: ProjectChoice, onPick: (ProjectChoice) -> Unit) {
    val machine = state.machine(p.ref.environmentId)
    val online = machine?.online == true
    val here = p.ref == state.project
    // An offline machine's project can be picked: its thread waits for it (T3 B1). Only drawn quieter.
    val dim = if (online) 1f else 0.7f
    Row(
        Modifier
            .tap(theme) { onPick(p) }
            .semantics { selected = here }
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        ProjectBadge(p.badge, 24.dp, ink = theme.text.primary)
        Column(Modifier.weight(1f)) {
            Text(p.name, Type.bodyM, theme.text.primary.copy(alpha = dim), maxLines = 1)
            val place = (machine?.name ?: "Unknown machine") + (if (online) "" else ", offline")
            Text("$place · ${p.path}", Type.labelM, theme.text.tertiary.copy(alpha = dim), maxLines = 1)
        }
        if (here) Icon(Icons.Check, theme.accent.text)
    }
}
