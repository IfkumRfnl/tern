package dev.terncode.feature.composer.newthread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.anchor
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.Composer
import dev.terncode.feature.composer.ComposerHost
import dev.terncode.feature.composer.dockBottom
import dev.terncode.feature.composer.rememberComposer

/** `.newt`: the question in the middle, checkout and branch above the composer. [active] is false while it is covered. */
@Composable
fun NewThreadScreen(
    theme: Theme,
    source: NewThreadSource,
    overlays: Overlays,
    host: ComposerHost,
    active: State<Boolean>,
    onBack: () -> Unit,
) {
    val control = remember(source, overlays) { NewThreadControl(source, overlays) }
    LaunchedEffect(control) { control.follow() }
    val composer = rememberComposer(source.composer, overlays, host)
    LaunchedEffect(composer, active.value) { composer.active = active.value }
    // The keyboard comes with the screen, as in the prototype.
    LaunchedEffect(composer) { composer.focus() }
    SideEffect { control.theme = theme }
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, "New thread", onBack = onBack, end = if (host.files == null) null else { { dev.terncode.design.components.IconButton(theme, Icons.Folder, "Files") { host.files?.invoke() } } })
        // Free room above to below as 1 to 1.6.
        Box(Modifier.weight(1f).fillMaxWidth(), BiasAlignment(0f, 1f / 1.3f - 1f)) { Hero(theme, control) }
        Column(Modifier.fillMaxWidth().dock(overlays, active.value).dockBottom().padding(horizontal = 12.dp)) {
            Options(theme, control)
            Composer(theme, composer)
        }
    }
}

@Composable
private fun Modifier.dock(overlays: Overlays, active: Boolean): Modifier {
    var height by remember { mutableStateOf(0) }
    LaunchedEffect(active, height) { if (active) overlays.dockHeight = height }
    return layout { m, c ->
        val p = m.measure(c)
        height = p.height
        layout(p.width, p.height) { p.place(0, 0) }
    }
}

private val Question = Type.ui(26f, 34f, 500, -0.5f)
private val WordPress = PressLook(radius = Radius.input)

@Composable
private fun Hero(theme: Theme, control: NewThreadControl) {
    val state = control.state
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
        Arrangement.spacedBy(14.dp),
        Alignment.CenterHorizontally,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("What should we build", Question, theme.text.primary)
            Row { InProject(theme, state.chosen?.name ?: "a project", control::openProjects) }
        }
        state.machine?.let { Machine(theme, it, control) }
    }
}

@Composable
private fun InProject(theme: Theme, name: String, onClick: () -> Unit) {
    val line = theme.text.tertiary
    Text("in ", Question, theme.text.primary)
    Box(
        Modifier
            .wide()
            .tap(theme, WordPress, onClick = onClick)
            .semantics { contentDescription = "Project $name, change" }
            .padding(8.dp),
    ) {
        Text(
            name, Question, theme.text.primary,
            Modifier.widthIn(max = 260.dp).drawBehind {
                val h = 1.5.dp.toPx()
                drawRect(line, Offset(0f, size.height - h), Size(size.width, h))
            },
            maxLines = 1,
        )
    }
    Text("?", Question, theme.text.primary)
}

/** `margin: -8px`: the touch area is larger than the word's place in the line. */
private fun Modifier.wide() = layout { m, c ->
    val p = m.measure(c)
    val edge = 8.dp.roundToPx()
    layout((p.width - 2 * edge).coerceAtLeast(0), (p.height - 2 * edge).coerceAtLeast(0)) { p.place(-edge, -edge) }
}

@Composable
private fun Machine(theme: Theme, m: MachineChoice, control: NewThreadControl) {
    val at = remember { Anchor() }
    Control(
        theme, m.icon.shape(), "on ${m.name}", "Machine ${m.name}, change",
        Modifier.anchor(at), opens = true,
    ) { control.machineMenu(at.bounds()) }
}

@Composable
private fun Options(theme: Theme, control: NewThreadControl) {
    val state = control.state
    val repos = remember { Anchor() }
    // A folder that is no repository can still hold tracked ones: a worktree takes them (T3 multi-repo projects).
    val many = state.repositories?.choices?.isNotEmpty() == true
    if (!state.isRepo && !many) return
    val held = state.repositories?.takeIf { state.worktree && many }
    Column {
        // One line: a long branch is cut before it takes a line of its own.
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val tree = if (state.worktree) "New worktree" else "Current checkout"
            Control(
                theme, if (state.worktree) Icons.Fork else Icons.Folder, tree, tree,
                Modifier.semantics {
                    role = Role.Switch
                    stateDescription = if (state.worktree) "On" else "Off"
                },
            ) { control.toggleTree() }
            if (held != null) {
                Control(theme, Icons.Folder, held.label, "Repositories in the new worktree: ${held.label}", Modifier.weight(1f, fill = false).anchor(repos), opens = true, warn = held.needsChoice) { control.openRepositories() }
            } else if (state.isRepo) Branch(theme, control, Modifier.weight(1f, fill = false))
        }
        if (held != null && state.isRepo) Branch(theme, control, Modifier)
        if (!state.isRepo && state.worktree) Text("Each repository starts from its own default branch", Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 10.dp, vertical = 14.dp), maxLines = 1)
    }
}

@Composable
private fun Branch(theme: Theme, control: NewThreadControl, modifier: Modifier) {
    val state = control.state
    val at = remember { Anchor() }
    if (state.base.isEmpty()) return
    Control(theme, Icons.Branch, branchLabel(state), "Branch ${state.base}, change", modifier.anchor(at), opens = true) { control.branchMenu(at.bounds()) }
}

/** `.nenv`, `.nctl` */
@Composable
private fun Control(
    theme: Theme,
    icon: IconShape,
    text: String,
    label: String,
    modifier: Modifier,
    opens: Boolean = false,
    warn: Boolean = false,
    onClick: () -> Unit,
) {
    val ink = if (warn) theme.status.warning else theme.text.secondary
    Row(
        modifier
            .tap(theme, WordPress, onClick = onClick)
            .semantics { contentDescription = label }
            .defaultMinSize(minHeight = 48.dp)
            .padding(horizontal = 10.dp),
        Arrangement.spacedBy(7.dp),
        Alignment.CenterVertically,
    ) {
        Icon(icon, ink, size = 16.dp)
        Text(text, Type.labelL, ink, Modifier.weight(1f, fill = false), maxLines = 1)
        if (opens) Icon(Icons.ChevronRight, theme.text.tertiary, size = 14.dp)
    }
}

/** T3 `resolveNewTaskBranchLabel`: a pull request's worktree, a remote start, or the branch. */
internal fun branchLabel(state: NewThreadState): String = when {
    !state.worktree -> state.base
    state.pull != null -> "From PR #${state.pull}"
    state.fromRemote -> "From ${state.base} (remote)"
    else -> "From ${state.base}"
}

internal fun MachineIcon.shape(): IconShape = when (this) {
    MachineIcon.Desktop -> Icons.Monitor
    MachineIcon.Laptop -> Icons.Laptop
    MachineIcon.Cloud -> Icons.Cloud
    MachineIcon.Server -> Icons.Server
}
