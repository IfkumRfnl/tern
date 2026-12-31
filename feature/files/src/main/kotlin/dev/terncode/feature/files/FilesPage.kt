package dev.terncode.feature.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Segment
import dev.terncode.design.components.Segmented
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import kotlinx.coroutines.flow.drop

private val Kinds = listOf(Segment("Names"), Segment("Contents"))

/** The tree of a folder; the search is at the thumb. [onOpen] gets a path inside it and a line, 0 for the start. */
@Composable
fun FilesPage(theme: Theme, model: FilesModel, title: String, onOpen: (String, Int) -> Unit, onBack: () -> Unit) {
    val query = rememberTextFieldState()
    var contents by remember { mutableStateOf(model.inContents) }
    LaunchedEffect(model, contents) {
        model.search(query.text.toString(), contents)
        snapshotFlow { query.text.toString() }.drop(1).collect { model.search(it, contents) }
    }
    Page(
        theme, title, onBack, busy = model.busy, end = { IconButton(theme, Icons.Refresh, "Read again") { model.reload() } },
        foot = {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                if (query.text.isNotEmpty()) Segmented(theme, Kinds, if (contents) 1 else 0, "Search in") { contents = it == 1 }
                TextField(theme, query, "Find in this folder", icon = Icons.Search)
            }
        },
    ) {
        if (model.words.isNotEmpty()) item("words") { PageWords(theme, model.words) }
        val names = model.names
        val lines = model.lines
        when {
            query.text.isNotBlank() && lines != null -> {
                if (lines.isEmpty() && !model.busy && !model.isUnread) item("none") { PageWords(theme, "Nothing found.") }
                items(lines) { f -> FoundRow(theme, f) { onOpen(f.path, f.line) } }
            }
            query.text.isNotBlank() && names != null -> {
                if (names.isEmpty() && !model.busy && !model.isUnread) item("none") { PageWords(theme, "Nothing by that name.") }
                items(names, { it.path }) { e ->
                    EntryRow(theme, e, 0, isOpen = false, whole = true) {
                        if (!e.folder) return@EntryRow onOpen(e.path, 0)
                        // A folder that was found shows in the tree, open.
                        model.reveal(e.path)
                        query.clearText()
                    }
                }
            }
            else -> {
                val shown = model.shown
                if (!model.isLoaded && model.words.isEmpty()) item("wait") { PageWords(theme, "Loading…") }
                if (model.isLoaded && shown.isEmpty()) item("empty") { PageWords(theme, "This folder is empty.") }
                items(shown, { it.path }) { e -> EntryRow(theme, e, e.depth, model.isOpen(e), whole = false) { if (e.folder) model.toggle(e) else onOpen(e.path, 0) } }
            }
        }
    }
}

@Composable
private fun EntryRow(theme: Theme, e: Entry, depth: Int, isOpen: Boolean, whole: Boolean, onClick: () -> Unit) {
    val quiet = e.ignored
    Row(
        Modifier.tap(theme, onClick = onClick).fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = (16 + depth * 18).dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
    ) {
        if (e.folder) Icon(if (isOpen) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary, size = 14.dp) else if (!whole) Spacer(Modifier.width(14.dp))
        Icon(if (e.folder) Icons.Folder else Icons.File, if (quiet) theme.text.tertiary else theme.text.secondary, size = 18.dp)
        Column(Modifier.weight(1f)) {
            Text(e.name, Type.bodyM, if (quiet) theme.text.tertiary else theme.text.primary, maxLines = 1)
            val where = e.path.substringBeforeLast('/', "")
            if (whole && where.isNotEmpty()) Text(where, Type.labelM, theme.text.tertiary, maxLines = 1)
        }
    }
}

@Composable
private fun FoundRow(theme: Theme, f: Found, onClick: () -> Unit) = Column(Modifier.tap(theme, onClick = onClick).fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(horizontal = 16.dp, vertical = 7.dp)) {
    Text(f.text, Type.codeS, theme.text.primary, maxLines = 2)
    Text("${f.path}:${f.line}", Type.labelM, theme.text.tertiary, maxLines = 1)
}
