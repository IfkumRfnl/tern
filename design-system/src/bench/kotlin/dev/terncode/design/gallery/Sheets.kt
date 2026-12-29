package dev.terncode.design.gallery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.PillToggle
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetRest
import dev.terncode.design.overlay.sheetHalf
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tapSelectable
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Two wide targets that an adb tap cannot miss, then the drag happens on the sheet itself. */
@Composable
internal fun SheetLab(theme: Theme, overlays: Overlays, probe: Probe) {
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(16.dp), Arrangement.spacedBy(16.dp)) {
        Button(theme, "Run settings sheet", Modifier.fillMaxWidth().height(96.dp)) { openRunSheet(theme, overlays, probe) }
        Button(theme, "List sheet", Modifier.fillMaxWidth().height(96.dp)) { openListSheet(theme, overlays, probe) }
        Text(LOREM, Type.bodyL, theme.text.primary)
    }
}

private const val LOREM =
    "Four scripts became one. Flags replace the copies now, and the output is byte for byte the same for the production " +
        "build. The old names still work and print where they went. This text is here so that the scrim has something to " +
        "darken, the way it has in a thread."

/** Marks the first composition and the first draw of a sheet's content. */
private fun Modifier.probed(probe: Probe): Modifier {
    probe.composed()
    return drawWithContent { probe.drawn(); drawContent() }
}

internal fun openRunSheet(theme: Theme, overlays: Overlays, probe: Probe) {
    probe.clicked("run")
    overlays.openSheet("Run settings") { RunBody(theme, Modifier.probed(probe)) }
}

internal fun openListSheet(theme: Theme, overlays: Overlays, probe: Probe) {
    probe.clicked("list")
    overlays.openSheet("Projects") { sheet ->
        Column(Modifier.probed(probe)) {
            SheetHeader(theme, "Project")
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(60) { i ->
                    ListRow(theme, "project-$i", icon = Icons.Folder, sub = "Studio Mac · ~/work/project-$i", onClick = sheet::close)
                }
            }
            Spacer(Modifier.navigationBarsPadding().height(12.dp))
        }
    }
}

internal fun openTwoRests(theme: Theme, overlays: Overlays, probe: Probe) {
    probe.clicked("two")
    overlays.openSheet("Run settings", full = true) { sheet ->
        Column(Modifier.probed(probe)) {
            if (sheet.rest == SheetRest.Half) {
                Column(Modifier.sheetHalf(sheet)) {
                    RunBody(theme, Modifier)
                    Button(theme, "All models", Modifier.padding(16.dp).fillMaxWidth()) { sheet.go(SheetRest.Full) }
                }
            } else {
                SheetHeader(theme, "All models") { IconButton(theme, Icons.Close, "Back to run settings") { sheet.go(SheetRest.Half) } }
                LazyColumn { items(80) { ListRow(theme, "Model $it", icon = Icons.Cube, onClick = { sheet.go(SheetRest.Half) }) } }
            }
        }
    }
}

private class Model(val name: String, val icon: IconShape, val note: String)

private val Models = listOf(
    Model("Opus 5.5", Icons.Claude, ""), Model("Sonnet 5.5", Icons.Claude, ""), Model("GPT-6.2 Sol", Icons.Codex, ""),
    Model("GPT-6 Astra", Icons.Codex, "Medium"), Model("Gemini 4 Pro", Icons.Gemini, "High"),
)
private val Efforts = listOf(Segment("Low"), Segment("Medium"), Segment("High"), Segment("Max"))
private val Access = listOf(Segment("Ask"), Segment("Edits"), Segment("Auto"), Segment("Full"))

/** The half sheet of the prototype (`.rhalf`), rebuilt from base components to compare them side by side. */
@Composable
internal fun RunBody(theme: Theme, modifier: Modifier) {
    var picked by remember { mutableIntStateOf(0) }
    var effort by remember { mutableIntStateOf(2) }
    var access by remember { mutableIntStateOf(1) }
    var fast by remember { mutableStateOf(false) }
    var ultra by remember { mutableStateOf(false) }
    Column(modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
        SheetHeader(theme, "This thread") { IconButton(theme, Icons.More, "More", size = 22.dp) { } }
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            for (r in 0..1) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (c in 0..2) Tile(theme, Models.getOrNull(r * 3 + c), r * 3 + c == picked, Modifier.weight(1f)) { picked = r * 3 + c }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Labelled(theme, "Effort") { Segmented(theme, Efforts, effort, "Effort") { effort = it } }
        Labelled(theme, "") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PillToggle(theme, "Fast", Icons.Bolt, fast) { fast = it }
                PillToggle(theme, "Ultracode", Icons.Stack, ultra) { ultra = it }
            }
        }
        Labelled(theme, "Access", last = true) { Segmented(theme, Access, access, "Access") { access = it } }
    }
}

@Composable
private fun Labelled(theme: Theme, label: String, last: Boolean = false, content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = if (last) 0.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Type.labelM, theme.text.secondary, Modifier.width(68.dp))
        content()
    }
}

private val TilePress = PressLook(radius = Radius.input)

/** Belongs to the composer feature later; here only so that the sheet has the prototype's content. */
@Composable
private fun Tile(theme: Theme, m: Model?, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val quiet = if (on) theme.accent.text else theme.text.tertiary
    Column(
        modifier
            .tapSelectable(theme, on, TilePress, onClick = onClick)
            .surface(if (on) theme.accent.subtle else Color.Transparent, if (on) theme.accent.base else theme.stroke.subtle, Radius.input)
            .height(60.dp)
            .padding(start = 10.dp, top = 9.dp, end = 9.dp, bottom = 8.dp),
        Arrangement.SpaceBetween,
    ) {
        Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(m?.icon ?: Icons.Cube, quiet, size = 16.dp)
            Spacer(Modifier.weight(1f))
            when {
                m == null -> Icon(Icons.ChevronRight, quiet, size = 16.dp)
                m.note.isEmpty() -> Icon(Icons.Star, quiet, size = 12.dp, weight = 1.7f, filled = true)
                else -> Text(m.note, Type.labelS, quiet, maxLines = 1)
            }
        }
        val ink = when {
            on -> theme.accent.text
            m == null -> theme.text.secondary
            else -> theme.text.primary
        }
        Text(m?.name ?: "All models", Type.labelL, ink, maxLines = 1)
    }
}
