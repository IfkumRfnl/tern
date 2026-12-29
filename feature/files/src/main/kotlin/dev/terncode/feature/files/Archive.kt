// An archive's entries, after T3 Code apps/mobile/src/features/files/ZipArchiveView.tsx (tree, filter, open an entry in the
// file viewers, "Load anyway" past the cap) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.files

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is read of an archive: its files, their tree, and whether there are more. */
private class Opened(val files: List<ZipItem>, val tree: List<ZipNode>, val more: Boolean)

@Composable
internal fun ArchiveFile(theme: Theme, file: File, modifier: Modifier, overlays: Overlays?, onEntry: (File) -> Unit) {
    var all by remember(file) { mutableStateOf(false) }
    val read by produceState<Opened?>(null, file, all) {
        value = withContext(Dispatchers.IO) {
            val (files, more) = runCatching { entriesOf(file, all) }.getOrDefault(emptyList<ZipItem>() to false)
            Opened(files, zipTree(files), more)
        }
    }
    val filter = rememberTextFieldState()
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var closed by remember(file) { mutableStateOf(emptySet<String>()) }
    var said by remember(file) { mutableStateOf("") }
    // What opened an entry opens the next. In memory while the archive is on screen, nowhere else.
    var password by remember(file) { mutableStateOf<CharArray?>(null) }
    val zip = read ?: return PageWords(theme, "Loading…", modifier)
    val q = filter.text.toString().trim()
    val shown = remember(zip, closed, q) { zipRows(zip.tree, closed, q) }
    LazyColumn(modifier, list, contentPadding = PaddingValues(bottom = 24.dp)) {
        item("count") { PageWords(theme, if (zip.files.isEmpty()) "Nothing can be read in it." else if (zip.more) "The first $LISTED files" else filesOf(zip.files.size)) }
        if (zip.files.size > 8) item("filter") { TextField(theme, filter, "Filter files", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), icon = Icons.Search) }
        if (said.isNotEmpty()) item("said") { PageWords(theme, said, bad = true) }
        if (q.isNotEmpty() && shown.isEmpty()) item("none") { PageWords(theme, "Nothing by that name.") }
        items(shown, { (if (it.node.item == null) "d" else "f") + it.node.path }) { r ->
            val e = r.node.item
            if (e == null) {
                val isOpen = q.isNotEmpty() || r.node.path !in closed
                TreeRow(theme, zipFolderLabel(r.node.label), filesOf(r.node.files), r.depth, isOpen) {
                    if (q.isEmpty()) closed = if (isOpen) closed + r.node.path else closed - r.node.path
                }
            } else TreeRow(theme, r.node.label, listOf(if (e.size >= 0) sizeOf(e.size) else "", if (e.locked) "encrypted" else "").filter { it.isNotEmpty() }.joinToString(" · "), r.depth, null, e.locked) {
                fun say(words: String) {
                    said = words
                    scope.launch { list.animateScrollToItem(0) }
                }
                fun take(with: CharArray?) {
                    scope.launch {
                        val out = withContext(Dispatchers.IO) { takeOut(file, e.name, file.parentFile?.parentFile ?: file.parentFile ?: file, with) }
                        when (out) {
                            is TakenOut.There -> {
                                if (e.locked) password = with
                                onEntry(out.file)
                            }
                            TakenOut.Wrong -> if (overlays == null) say("${r.node.label} is encrypted.") else overlays.ask(
                                "Password", "Password", "Open", about = if (with == null) "${r.node.label} is encrypted." else "That password does not open ${r.node.label}. Try again.", hidden = true, exact = true,
                            ) { take(it.toCharArray()) }
                            TakenOut.TooLarge -> say("${r.node.label} is too large to open on this phone.")
                            TakenOut.Unreadable -> say("${r.node.label} cannot be read here. Open the archive in another app.")
                        }
                    }
                }
                said = ""
                if (e.size > ENTRY_MOST) say("${r.node.label} is too large to open on this phone.") else take(if (e.locked) password else null)
            }
        }
        if (zip.more) item("more") { ListRow(theme, "Load anyway", icon = Icons.ArrowDown, sub = "List every file; a large archive takes a while", onClick = { all = true }) }
    }
}

private fun filesOf(n: Int) = if (n == 1) "1 file" else "$n files"

/** [isOpen]: of a folder; null for a file. */
@Composable
private fun TreeRow(theme: Theme, name: String, sub: String, depth: Int, isOpen: Boolean?, locked: Boolean = false, onClick: () -> Unit) = Row(
    Modifier.tap(theme, onClick = onClick).fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = (16 + minOf(depth, 8) * 18).dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    if (isOpen != null) Icon(if (isOpen) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary, size = 14.dp) else Spacer(Modifier.width(14.dp))
    Icon(if (isOpen != null) Icons.Folder else if (locked) Icons.Key else Icons.File, theme.text.secondary, size = 18.dp)
    Text(name, Type.bodyM, theme.text.primary, Modifier.weight(1f), maxLines = 1)
    Text(sub, Type.labelM, theme.text.tertiary, maxLines = 1)
}
