package dev.terncode.design.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Avatar
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.ChipTone
import dev.terncode.design.components.EnvDot
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.PillToggle
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.SegmentedSize
import dev.terncode.design.components.SplitChip
import dev.terncode.design.components.SplitPart
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.components.Toggle
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Brands
import dev.terncode.design.icons.EffortBars
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.icons.Tern
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.MenuAlign
import dev.terncode.design.overlay.MenuItem
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.ToastAction
import dev.terncode.design.overlay.anchor
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.tabular

@Composable
internal fun PartsPage(theme: Theme, overlays: Overlays, mode: ThemeMode, onMode: (ThemeMode) -> Unit, probe: Probe) {
    LazyColumn(Modifier.safeDrawingPadding()) {
        item {
            Segmented(
                theme, Modes, ThemeMode.entries.indexOf(mode), "Theme", Modifier.padding(16.dp),
            ) { onMode(ThemeMode.entries[it]) }
        }
        item { Types(theme) }
        item { Buttons(theme, overlays) }
        item { Chips(theme, overlays) }
        item { Choices(theme) }
        item { Rows(theme, overlays) }
        item { Fields(theme) }
        item { MarksAndProgress(theme) }
        item { Layers(theme, overlays, probe) }
        item { IconSheet(theme) }
        item { Spacer(Modifier.height(40.dp)) }
    }
}

private val Modes = listOf(Segment("System"), Segment("Dark"), Segment("Light"))

@Composable
private fun Section(theme: Theme, title: String, content: @Composable () -> Unit) {
    SectionHeader(theme, title)
    Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) { content() }
}

private val Timer = Type.labelM.tabular()

@Composable
private fun Types(theme: Theme) = Section(theme, "Type") {
    val ink = theme.text.primary
    Text("title.l Tidy the build scripts", Type.titleL, ink)
    Text("title.m Tidy the build scripts", Type.titleM, ink)
    Text("body.l Four scripts became one. Output is byte for byte the same.", Type.bodyL, ink)
    Text("body.m Sending during a run", Type.bodyM, ink)
    Text("label.l Review request", Type.labelL, ink)
    Text("label.m mira@example.com", Type.labelM, theme.text.secondary)
    Text("label.s 11:28 PM", Type.labelS, theme.text.tertiary)
    Text("label.m tabular 11m 11s 00m 07s", Timer, theme.text.secondary)
    Text("code.block val a = b?.c ?: 0xFF // != >=", Type.codeBlock, theme.code.syntax.keyword)
    Text("code.s ├── src │ └── main.kt", Type.codeS, theme.text.secondary)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Wrap(content: @Composable () -> Unit) =
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { content() }

@Composable
private fun Buttons(theme: Theme, overlays: Overlays) = Section(theme, "Buttons") {
    var guarded by remember { mutableStateOf(true) }
    val say = { t: String -> overlays.toast(t) }
    Wrap {
        Button(theme, "Primary", kind = ButtonKind.Primary) { say("Primary") }
        Button(theme, "Secondary", icon = Icons.Globe) { say("Secondary") }
        Button(theme, "Delete", kind = ButtonKind.Danger) { say("Delete") }
        Button(theme, "Quiet", kind = ButtonKind.Quiet) { say("Quiet") }
        Button(theme, "Small", small = true) { guarded = !guarded }
        Button(theme, "Disabled", enabled = false) { }
        Button(theme, "Guarded", kind = ButtonKind.Primary, guarded = guarded) { say("Guarded") }
    }
    Row {
        IconButton(theme, Icons.Back, "Back", size = 22.dp) { say("Back") }
        IconButton(theme, Icons.More, "More", size = 22.dp) { say("More") }
        IconButton(theme, Icons.Copy, "Copy", onLongClick = { say("Held") }) { say("Copy") }
    }
}

@Composable
private fun Chips(theme: Theme, overlays: Overlays) = Section(theme, "Chips") {
    var fast by remember { mutableStateOf(false) }
    var ultra by remember { mutableStateOf(true) }
    val say = { t: String -> overlays.toast(t) }
    Wrap {
        Chip(theme, "Wrap", icon = Icons.Wrap) { say("Wrap") }
        Chip(theme, "Shown", tone = ChipTone.Accent, icon = Icons.Eye, start = 9.dp) { say("Shown") }
        Chip(theme, "Full", icon = Icons.Shield, start = 9.dp) { say("Full") }
        Chip(theme, "All") { say("All") }
        SplitChip(
            theme, Brands.Claude, SplitPart("Opus 5.5", "Model Opus 5.5") { say("Model") },
            SplitPart("High", "Effort High") { say("Effort") }, marks = if (fast) BoltOnly else emptyList(),
        )
        SplitChip(theme, Brands.Other, SplitPart("Local", "Model Local") { say("Model") }, null)
        PillToggle(theme, "Fast", Icons.Bolt, fast) { fast = it }
        PillToggle(theme, "Ultracode", Icons.Stack, ultra) { ultra = it }
    }
}

private val BoltOnly: List<IconShape> = listOf(Icons.Bolt)
private val Efforts = listOf(Segment("Low"), Segment("Medium"), Segment("High"), Segment("Max"))
private val Access = listOf(Segment("Ask"), Segment("Edits"), Segment("Auto"), Segment("Full"))

@Composable
private fun Choices(theme: Theme) = Section(theme, "Segmented and toggle") {
    var effort by remember { mutableIntStateOf(2) }
    var access by remember { mutableIntStateOf(3) }
    var on by remember { mutableStateOf(true) }
    Segmented(theme, Efforts, effort, "Effort") { effort = it }
    Segmented(theme, Access, access, "Access") { access = it }
    Segmented(theme, Efforts, effort, "Effort small", size = SegmentedSize.Small) { effort = it }
    Row {
        Toggle(theme, on, "On", under = theme.bg.base) { on = it }
        Toggle(theme, !on, "Off", under = theme.bg.base) { on = !it }
        Toggle(theme, true, "Locked", enabled = false, under = theme.bg.base) { }
        Toggle(theme, false, "Locked off", enabled = false, under = theme.bg.base) { }
    }
}

@Composable
private fun Rows(theme: Theme, overlays: Overlays) {
    var on by remember { mutableStateOf(true) }
    SectionHeader(theme, "Needs you", count = "2")
    ListRow(theme, "Terminal", icon = Icons.Terminal, onClick = { overlays.toast("Terminal") }) { OpensEnd(theme, "2") }
    SectionHeader(theme, "Group", place = HeaderPlace.Group)
    CardGroup(theme) {
        ListRow(theme, "Hidden models", icon = Icons.Cube, onClick = { overlays.toast("Hidden models") }) { OpensEnd(theme, "3") }
        ListRow(theme, "Threads", Modifier.divider(theme, 48.dp), Icons.Threads, "Always on") {
            Toggle(theme, on, "Threads") { on = it }
        }
        ListRow(theme, "No icon", Modifier.divider(theme, 48.dp))
        ListRow(theme, "After no icon", Modifier.divider(theme, 16.dp), Icons.Calendar)
    }
}

@Composable
private fun Fields(theme: Theme) = Section(theme, "Field") {
    TextField(theme, rememberTextFieldState(), "Find a project", icon = Icons.Search)
    TextField(theme, rememberTextFieldState("mira@"), "Email", icon = Icons.Mail, error = true)
}

@Composable
private fun MarksAndProgress(theme: Theme) = Section(theme, "Marks and progress") {
    var busy by remember { mutableStateOf(true) }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        for (i in 0 until theme.marks.avatar.size) Avatar("TLHQGB".substring(i, i + 1), theme.marks.avatar[i], small = i > 3)
        Avatar("E", theme.marks.avatar[0], env = theme.marks.env.laptop, under = theme.bg.base)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        EnvDot(theme, theme.marks.env.studio)
        EnvDot(theme, theme.marks.env.cloud, online = false)
        EffortBars(2, 4, theme.text.secondary)
        Tern(theme.accent.text, size = 16.dp, flying = true)
        Tern(theme.accent.text, size = 28.dp, stroke = 1.4.dp)
        Tern(theme.accent.text, size = 96.dp, flying = true, label = "Working")
        Icon(Icons.Star, theme.text.tertiary, size = 12.dp, weight = 1.7f, filled = true)
    }
    HairlineProgress(theme, busy)
    Button(theme, if (busy) "Stop the line" else "Run the line", small = true) { busy = !busy }
}

@Composable
private fun Layers(theme: Theme, overlays: Overlays, probe: Probe) = Section(theme, "Sheet, menu, toast") {
    val start = remember { Anchor() }
    val end = remember { Anchor() }
    Wrap {
        Button(theme, "Sheet") { openRunSheet(theme, overlays, probe) }
        Button(theme, "List sheet") { openListSheet(theme, overlays, probe) }
        Button(theme, "Two rests") { openTwoRests(theme, overlays, probe) }
        Button(theme, "Menu", Modifier.anchor(start)) { overlays.openMenu(start.bounds(), sampleMenu(overlays)) }
        Button(theme, "Menu above", Modifier.anchor(end)) {
            overlays.openMenu(end.bounds(), sampleMenu(overlays), MenuPlace(MenuAlign.End, up = true, head = "Send as"))
        }
        Button(theme, "Toast") { overlays.toast("Copied") }
        Button(theme, "Toast, action") { overlays.toast("Snoozed until tomorrow 9:00 AM", ToastAction("Undo") { overlays.toast("Undone") }) }
    }
}

internal fun sampleMenu(overlays: Overlays): List<MenuItem> = listOf(
    MenuItem.Action("Rename", Icons.Pencil) { overlays.toast("Rename") },
    MenuItem.Action("Studio Mac", Icons.Monitor, "Local · 4 ms", selected = true) { },
    MenuItem.Action("Mark as unread", Icons.Dot) { },
    MenuItem.Line,
    MenuItem.Action("Delete", Icons.Trash, danger = true) { overlays.toast("Deleted") },
)

@Composable
private fun IconSheet(theme: Theme) = Section(theme, "Icons") {
    Wrap { for (i in AllIcons) Icon(i, theme.text.primary, size = 22.dp) }
    Wrap { for (i in AllIcons) Icon(i, theme.text.secondary, size = 16.dp) }
}

internal val AllIcons: List<IconShape> = with(Icons) {
    listOf(
        Back, More, Gear, Search, Compose, Threads, PullRequest, Merged, Issue, Workflow, Plus, ArrowUp, Stop, Copy, Fork,
        ChevronRight, ChevronDown, Check, Close, Clock, Archive, Pin, Dot, Trash, Link, Terminal, File, Folder, Pencil,
        Thought, Globe, Phone, Branch, Agents, Layers, Star, EyeOff, Eye, Bolt, Stack, Shield, Plan, Image, Camera, Wrap,
        Expand, ArrowDown, Refresh, Monitor, Laptop, Cloud, Server, Mail, Key, User, Sun, TextSize, Info, Logout, Share,
        Undo, Warning, Calendar, Bell, Cube, Tag, Select, Steer, Queue, Question, Box, Slash, At, Chart, Claude, Codex,
        Gemini, LocalModel,
    )
}
