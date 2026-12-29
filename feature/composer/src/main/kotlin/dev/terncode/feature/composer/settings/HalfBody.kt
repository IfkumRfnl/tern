package dev.terncode.feature.composer.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.PillToggle
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.SegmentedSize
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Anchor
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.anchor
import dev.terncode.design.overlay.sheetHalf
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.model.Access
import dev.terncode.feature.composer.model.OptionValue
import dev.terncode.feature.composer.model.SelectControl
import dev.terncode.feature.composer.model.ToggleControl

/**
 * `.rhalf`: everything common on one screen, made from the model's descriptors. Each section is one part of the prepared
 * sheet. Half is measured only when it is whole.
 */
@Composable
internal fun HalfBody(theme: Theme, model: RunSheet, sheet: SheetState, modifier: Modifier) {
    val half = if (sheet.reached(PARTS)) modifier.sheetHalf(sheet) else modifier
    Column(
        half
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(bottom = 16.dp),
    ) { HalfSections(theme, model, sheet) }
}

/** The parts, in the order they are composed. */
@Composable
internal fun HalfSections(theme: Theme, model: RunSheet, sheet: SheetState) {
    if (sheet.reached(1)) HalfHead(theme, model)
    if (sheet.reached(2)) Tiles(theme, model, sheet)
    if (sheet.reached(3)) Effort(theme, model.run)
    if (sheet.reached(4)) Selects(theme, model.run)
    if (sheet.reached(5)) Toggles(theme, model.run)
    if (sheet.reached(PARTS)) AccessRow(theme, model.run)
}

private const val PARTS = 6

@Composable
private fun HalfHead(theme: Theme, model: RunSheet) {
    val at = remember { Anchor() }
    SheetHeader(theme, model.title) {
        IconButton(theme, Icons.More, "More", Modifier.anchor(at), size = 22.dp) { model.run.moreMenu(at.bounds(), model::refresh) }
    }
}

@Composable
private fun Tiles(theme: Theme, model: RunSheet, sheet: SheetState) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
        TileGrid(theme, model, sheet)
        val note = model.run.note
        if (note.isNotEmpty()) {
            Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Info, theme.text.secondary, Modifier.padding(top = 1.dp), size = 16.dp)
                Text(note, Type.labelM, theme.text.secondary)
            }
        }
    }
}

/** `.rsec.ln`: the label beside its control. */
@Composable
private fun Labelled(theme: Theme, label: String, last: Boolean = false, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = if (last) 0.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Type.labelM, theme.text.secondary, Modifier.width(68.dp).padding(end = 4.dp), maxLines = 2)
        content()
    }
}

@Composable
private fun Effort(theme: Theme, run: RunControl) {
    run.effort?.let { Labelled(theme, "Effort") { Select(theme, run, it, "Effort") } }
}

@Composable
private fun Selects(theme: Theme, run: RunControl) {
    for (s in run.selects) key(s.id) { Labelled(theme, s.label) { Select(theme, run, s, s.label) } }
    for (u in run.unknown) key(u.id) { Labelled(theme, u.label) { Text(u.value.ifEmpty { "Set elsewhere" }, Type.bodyM, theme.text.tertiary) } }
}

/** Side by side or a menu. Another model's choices are another control: no thumb travels between them. */
@Composable
private fun Select(theme: Theme, run: RunControl, s: SelectControl, label: String) = key(run.key) {
    if (s.segmented) {
        val segments = remember(s.choices) { s.words.map { Segment(it) } }
        Segmented(theme, segments, s.selected, label, text = if (s.tight) SegmentedSize.Small.text else SegmentedSize.Normal.text) { run.option(s.id, OptionValue.Text(s.choices[it].id)) }
    } else {
        val at = remember { Anchor() }
        Row(
            Modifier
                .anchor(at)
                .tap(theme, MenuPress) { run.selectMenu(s, at.bounds()) }
                .semantics { contentDescription = "$label, ${s.value}" }
                .fillMaxWidth()
                .surface(theme.bg.track, theme.stroke.subtle, Radius.input)
                .defaultMinSize(minHeight = 50.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(s.value.ifEmpty { "Default" }, Type.labelL, theme.text.primary, Modifier.weight(1f), maxLines = 1)
            Icon(Icons.ChevronDown, theme.text.tertiary, size = 18.dp)
        }
    }
}

private val MenuPress = PressLook(radius = Radius.input)

@Composable
private fun Toggles(theme: Theme, run: RunControl) {
    val toggles = run.toggles
    if (toggles.isEmpty()) return
    Labelled(theme, "") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (t in toggles) key(t.key) { OneToggle(theme, run, t) }
        }
    }
}

@Composable
private fun OneToggle(theme: Theme, run: RunControl, t: ToggleControl) {
    PillToggle(theme, t.label, toggleIcon(t.id), t.on) { run.option(t.id, t.value(it)) }
}

/** Accesses that cannot be had here are greyed, with the reason under the row, as T3's picker shows them (thread-settings-options.ts). */
@Composable
private fun AccessRow(theme: Theme, run: RunControl) {
    val choices = run.access
    val denied = run.accessDenied
    val segments = remember(choices, denied) { choices.map { Segment(it.label, dimmed = it in denied) } }
    val why = deniedWords(choices, denied)
    Labelled(theme, "Access", last = true) {
        // Nothing more than the row while every access can be had: the sheet keeps its height.
        if (why == null) Segmented(theme, segments, choices.indexOf(run.accessNow), "Access") { run.setAccess(choices[it]) } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Segmented(theme, segments, choices.indexOf(run.accessNow), "Access") { run.setAccess(choices[it]) }
            Text(why, Type.labelS, theme.text.tertiary, Modifier.padding(horizontal = 4.dp))
        }
    }
}

/** One line for each reason, naming the accesses it holds back. */
internal fun deniedWords(choices: List<Access>, denied: Map<Access, String>): String? =
    choices.filter { it in denied }.groupBy { denied.getValue(it) }.entries
        .joinToString("\n") { (why, modes) -> modes.joinToString(", ") { it.label } + ": " + why }.ifEmpty { null }
