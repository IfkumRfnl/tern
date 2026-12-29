// The repositories of a new worktree follow T3 Code apps/mobile/src/features/threads/NewTaskContextPickerScreens.tsx
// (NewTaskRepositoriesPickerRouteScreen) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.composer.newthread

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.Text
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** Ticks the tracked repositories a new worktree takes; [onChoose] gets the whole new choice. */
@Composable
internal fun RepoSheet(theme: Theme, control: NewThreadControl, onChoose: (List<String>) -> Unit) {
    val selection = control.state.repositories
    val choices = selection?.choices
    val chosen = selection?.selected.orEmpty().toSet()
    val highest = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.6f).toDp() }
    Column(Modifier.sheetBottom(14.dp)) {
        SheetHeader(theme, "Repositories")
        if (choices.isNullOrEmpty()) {
            Text(if (choices == null) "Loading repositories…" else "This project tracks no repositories", Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 16.dp, vertical = 20.dp))
            return@Column
        }
        Text(
            if (selection.needsChoice) "Choose the repositories this thread works on." else "Each gets its own worktree on the thread's branch.",
            Type.labelM, theme.text.tertiary, Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp)) {
            Button(theme, "Select all", small = true, enabled = chosen.size != choices.size) { onChoose(choices.map { it.path }) }
            Button(theme, "Select none", small = true, enabled = selection.needsChoice || chosen.isNotEmpty()) { onChoose(emptyList()) }
        }
        LazyColumn(Modifier.heightIn(max = highest)) {
            items(choices, key = { it.path }) { c ->
                val on = c.path in chosen
                ListRow(
                    theme, c.name,
                    Modifier.semantics {
                        role = Role.Checkbox
                        selected = on
                    },
                    icon = Icons.Folder,
                    sub = c.relative?.takeIf { it != c.name },
                    onClick = { onChoose(choices.filter { (it.path == c.path) != (it.path in chosen) }.map { it.path }) },
                ) { if (on) Icon(Icons.Check, theme.accent.text) }
            }
        }
    }
}
