// After T3 Code apps/mobile/src/features/threads/ThreadGroupEditSheet.tsx and client-runtime threadGroupEditor.ts
// (groupDraft, editedThreadGroup) at bd8b92385. MIT, see NOTICE. The icons offered are Tern's own shapes.
package dev.terncode.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.SheetState
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.press.tap
import dev.terncode.design.project.ProjectColors
import dev.terncode.design.project.ProjectMark
import dev.terncode.design.tokens.Theme
import dev.terncode.feature.inbox.model.GroupIcon
import dev.terncode.feature.inbox.model.GroupIconKind
import dev.terncode.feature.inbox.model.RowGroup
import dev.terncode.feature.inbox.model.groupNameOf
import dev.terncode.feature.inbox.row.GroupGlyphs
import java.text.BreakIterator

/** A group's name and icon; [save] gets the group as the user left it. */
internal fun Overlays.openGroupSheet(group: RowGroup, save: (RowGroup) -> Unit) {
    openSheet("Edit group") { sheet -> GroupSheet(theme, sheet, group, save) }
}

/** What the sheet holds while it is open. */
private class GroupDraft(private val was: RowGroup, val name: TextFieldState, val emoji: TextFieldState, val letters: TextFieldState) {
    var kind by mutableStateOf(was.icon?.kind ?: GroupIconKind.Lucide)
    var color by mutableStateOf(was.icon?.color?.ifEmpty { null } ?: GroupIcon.COLOR)
    var glyph by mutableStateOf(was.icon?.takeIf { it.kind == GroupIconKind.Lucide }?.value)

    /** Null while it cannot be saved. */
    fun group(): RowGroup? {
        val name = groupNameOf(name.text.toString()) ?: return null
        val icon = when (kind) {
            GroupIconKind.Lucide -> glyph?.let { GroupIcon(kind, it, color) }
            GroupIconKind.Emoji -> emoji.text.toString().trim().takeIf { it.length in 1..MOST_EMOJI && graphemes(it) == 1 && !it[0].isLetterOrDigit() }?.let { GroupIcon(kind, it) } ?: return null
            GroupIconKind.Monogram -> letters.text.toString().trim().uppercase().takeIf { graphemes(it) in 1..2 }?.let { GroupIcon(kind, it, color) } ?: return null
        }
        return RowGroup(was.id, name, icon)
    }

    fun clear() {
        kind = GroupIconKind.Lucide
        glyph = null
    }

    private fun graphemes(s: String): Int {
        val it = BreakIterator.getCharacterInstance().apply { setText(s) }
        var n = 0
        while (it.next() != BreakIterator.DONE) n++
        return n
    }

    private companion object {
        const val MOST_EMOJI = 32
    }
}

@Composable
private fun GroupSheet(theme: Theme, sheet: SheetState, was: RowGroup, save: (RowGroup) -> Unit) {
    val name = rememberTextFieldState(was.name)
    val emoji = rememberTextFieldState(was.icon?.takeIf { it.kind == GroupIconKind.Emoji }?.value.orEmpty())
    val letters = rememberTextFieldState(was.icon?.takeIf { it.kind == GroupIconKind.Monogram }?.value ?: ProjectMark.monogram(was.name))
    val draft = remember { GroupDraft(was, name, emoji, letters) }
    val next by remember { derivedStateOf { draft.group() } }
    Column(Modifier.fillMaxWidth().sheetBottom(16.dp, keyboard = true)) {
        SheetHeader(theme, "Edit group")
        Column(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp)) {
            TextField(theme, name, "Group name")
            Segmented(theme, KINDS, draft.kind.ordinal, "Kind of icon") { draft.kind = GroupIconKind.entries[it] }
            when (draft.kind) {
                GroupIconKind.Lucide -> Glyphs(theme, draft)
                GroupIconKind.Emoji -> TextField(theme, emoji, "One emoji")
                GroupIconKind.Monogram -> TextField(theme, letters, "One or two letters")
            }
            if (draft.kind != GroupIconKind.Emoji) Colors(theme, draft)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (was.icon != null) Button(theme, "Remove icon", Modifier.weight(1f)) { draft.clear() } else Button(theme, "Cancel", Modifier.weight(1f)) { sheet.close() }
                Button(theme, "Save", Modifier.weight(1f), ButtonKind.Primary, enabled = next != null) {
                    next?.let {
                        sheet.close()
                        save(it)
                    }
                }
            }
        }
    }
}

private val KINDS = listOf(Segment("Icon"), Segment("Emoji"), Segment("Letters"))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Glyphs(theme: Theme, draft: GroupDraft) {
    val query = rememberTextFieldState()
    val shown by remember { derivedStateOf { query.text.toString().trim().lowercase().replace(' ', '-').let { q -> GroupGlyphs.all.entries.filter { q in it.key } } } }
    val ink = ProjectColors.ink(ProjectMark.colorIndex(draft.color) ?: 0)
    TextField(theme, query, "Search icons", icon = Icons.Search)
    FlowRow(Modifier.fillMaxWidth().heightIn(max = 184.dp).verticalScroll(rememberScrollState()), Arrangement.SpaceBetween) {
        for ((name, shape) in shown) {
            val on = draft.glyph == name
            Box(
                Modifier.size(46.dp).tap(theme, label = name.replace('-', ' ')) { draft.glyph = if (on) null else name }
                    .semantics { selected = on }
                    .then(if (on) Modifier.background(theme.bg.inset, RoundedCornerShape(10.dp)).border(1.5.dp, ink, RoundedCornerShape(10.dp)) else Modifier),
                Alignment.Center,
            ) { Icon(shape, if (on) ink else theme.text.secondary, size = 22.dp) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Colors(theme: Theme, draft: GroupDraft) = FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, maxItemsInEachRow = 9) {
    ProjectMark.COLORS.forEachIndexed { i, name ->
        val on = draft.color == name
        Box(
            Modifier.size(38.dp).tap(theme, label = name) { draft.color = name }.semantics { selected = on; contentDescription = name },
            Alignment.Center,
        ) {
            Box(Modifier.size(26.dp).background(ProjectColors.ink(i), CircleShape).then(if (on) Modifier.border(2.5.dp, theme.text.primary, CircleShape) else Modifier))
        }
    }
}
