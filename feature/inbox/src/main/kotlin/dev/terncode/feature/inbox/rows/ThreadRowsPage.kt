// After T3 Code apps/mobile/src/features/settings/SettingsThreadRowsRouteScreen.tsx at bd8b92385 (MIT, see
// NOTICE); the lines of items are in LayoutLanes.kt.
package dev.terncode.feature.inbox.rows

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.Chip
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.Text
import dev.terncode.design.components.Toggle
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.inbox.model.RowItem
import dev.terncode.feature.inbox.model.RowLayout
import dev.terncode.feature.inbox.model.RowLineAt
import dev.terncode.feature.inbox.model.RowToken
import dev.terncode.feature.inbox.model.SwipeAct
import dev.terncode.feature.inbox.model.SwipeChoice
import dev.terncode.feature.inbox.row.RowChoices
import kotlin.random.Random

/** Keeps what the user chose; [RowChoices] has it at once. */
interface RowChooser {
    fun layout(next: RowLayout)
    fun swipes(next: SwipeChoice)
    fun tint(on: Boolean)
}

/** Settings, Thread rows: what a row shows and on which line, its height, and what a swipe offers. */
@Composable
fun ThreadRowsPage(theme: Theme, chooser: RowChooser, overlays: Overlays, onBack: () -> Unit) {
    val layout = RowChoices.layout
    val swipes = RowChoices.swipes
    // The first look shows chosen examples; each seed a mix of its own (T3 `seededPreviewRandom`).
    var seed by rememberSaveable { mutableStateOf<Int?>(null) }
    Page(theme, "Thread rows", onBack) {
        item {
            Row(Modifier.fillMaxWidth().padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionHeader(theme, "Preview", Modifier.weight(1f), place = HeaderPlace.Group)
                Chip(theme, "Randomize", icon = Icons.Refresh) { seed = Random.nextInt() }
            }
        }
        item { RowsPreview(theme, seed) }
        item { LayoutLanes(theme, layout, chooser, overlays) }
        item { PageWords(theme, "Touch and hold an item to drag it to another line, or to Hidden to hide it. Tap it for the same moves, or to change how it shows. A thread's status takes the place of its time.") }
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Row height", Type.labelS, theme.text.secondary, Modifier.padding(start = 4.dp, top = 12.dp, bottom = 8.dp))
                Segmented(theme, remember { listOf(Segment("Fit each thread"), Segment("Same height")) }, if (layout.sameHeight) 1 else 0, "Row height") {
                    chooser.layout(layout.copy(sameHeight = it == 1))
                }
                Button(theme, "Reset to default", Modifier.fillMaxWidth().padding(top = 12.dp), ButtonKind.Quiet, enabled = layout != RowLayout.DEFAULT) { chooser.layout(RowLayout.DEFAULT) }
            }
        }
        item { SectionHeader(theme, "Swipe actions", place = HeaderPlace.Group) }
        item {
            CardGroup(theme) {
                Column {
                    SwipeRow(theme, "Full swipe", swipes.full, SwipeAct.entries, overlays) { chooser.swipes(swipes.full(it)) }
                    SwipeRow(theme, "Second button", swipes.second, SwipeAct.entries.filter { it != swipes.full }, overlays) { chooser.swipes(swipes.second(it)) }
                    if (swipes != SwipeChoice()) ListRow(theme, "Reset swipe actions", icon = Icons.Undo, onClick = { chooser.swipes(SwipeChoice()) })
                }
            }
        }
        item { PageWords(theme, "A full swipe runs the first button. Snooze opens the times to choose from.") }
        item { SectionHeader(theme, "Thread groups", place = HeaderPlace.Group) }
        item {
            CardGroup(theme) {
                ListRow(theme, "Tint groups", sub = "A group's colour stands behind its threads") { Toggle(theme, RowChoices.groupTint, "Tint groups", onChange = chooser::tint) }
            }
        }
    }
}

@Composable
private fun SwipeRow(theme: Theme, title: String, now: SwipeAct, all: List<SwipeAct>, overlays: Overlays, pick: (SwipeAct) -> Unit) =
    ListRow(theme, title, onClick = { overlays.choose(title, all.map { Choice(it, it.label, if (it == now) "Now" else null) }, done = pick) }) {
        Text(now.label, Type.bodyM, theme.text.secondary, maxLines = 1)
    }

internal fun change(layout: RowLayout, line: RowLineAt, at: Int, token: RowToken, chooser: RowChooser, overlays: Overlays) {
    val choices = buildList<Choice<RowLayout>> {
        if (line != RowLineAt.Hidden) {
            for (form in token.item.forms) if (form != token.form) add(Choice(layout.form(line, at, form), "Show as: ${formWord(form)}"))
            if (at > 0) add(Choice(layout.move(line, at, line, at - 1), "Move left"))
            if (at < layout[line].lastIndex) add(Choice(layout.move(line, at, line, at + 1), "Move right"))
        }
        for (to in RowLineAt.entries) {
            if (to == line || to == RowLineAt.Hidden && token.item == RowItem.Title) continue
            add(Choice(layout.move(line, at, to), if (to == RowLineAt.Hidden) (if (token.item == RowItem.Spacer) "Remove" else "Hide") else "Move to ${to.label.lowercase()}"))
        }
    }
    overlays.choose(token.item.label, choices, done = chooser::layout)
}

internal fun RowToken.label(): String = if (form == null || form == item.forms.first()) item.label else "${item.label} · ${formWord(form).lowercase()}"

private fun formWord(form: String): String = when (form) {
    "compact" -> "Icon only"
    "wide" -> "Icon and name"
    "wrap" -> "Wrap to two lines"
    else -> "One line"
}
