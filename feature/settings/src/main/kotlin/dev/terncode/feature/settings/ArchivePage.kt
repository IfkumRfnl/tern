package dev.terncode.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.calls.Answer
import dev.terncode.calls.at
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.list
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.TextField
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.confirm
import dev.terncode.design.tokens.Theme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

data class ArchivedThread(val environmentId: String, val id: String, val title: String, val project: String, val machine: String, val archivedAt: String)

/** Of one machine, newest first. Subagents' threads are not listed, nor those its tags hide (T3 archivedThreads.ts at 678a906e). */
internal fun archived(m: MachineCalls, json: kotlinx.serialization.json.JsonElement?): List<ArchivedThread> {
    val projects = json.list("projects").associate { it.words("id") to it.words("title") }
    val settings = m.config.value.at("settings")
    val hidden = ArchiveTags.hidden(json.list("threads"), settings.at("hideTaggedThreads"), settings.at("hiddenThreadTags"))
    return json.list("threads").filter { (it as? kotlinx.serialization.json.JsonObject)?.get("lineage").text("relationshipToParent") != "subagent" && it.words("id") !in hidden }
        .map { t -> ArchivedThread(m.environmentId, t.words("id"), t.words("title"), projects[t.text("projectId")].orEmpty(), m.name, t.words("archivedAt")) }
        .sortedByDescending { it.archivedAt }
}

@Composable
fun ArchivePage(theme: Theme, machines: List<MachineCalls>, overlays: Overlays, onOpen: (ArchivedThread) -> Unit, order: suspend (MachineCalls, String, String) -> String?, onBack: () -> Unit) {
    var all by remember { mutableStateOf<List<ArchivedThread>?>(null) }
    var words by remember { mutableStateOf("") }
    var round by remember { mutableIntStateOf(0) }
    var only by remember { mutableStateOf<String?>(null) }
    var oldest by remember { mutableStateOf(false) }
    val query = rememberTextFieldState()
    // A machine that comes later is asked then: until one is there nothing is known, and not "nothing archived".
    val there = machines.filter { key(it.environmentId) { it.online.collectAsState().value } }
    LaunchedEffect(round, there.map { it.environmentId }) {
        if (there.isEmpty()) return@LaunchedEffect
        val answers = coroutineScope { there.map { m -> async { m to m.ask("orchestration.getArchivedShellSnapshot", millis = 60_000) } }.awaitAll() }
        all = answers.flatMap { (m, a) -> archived(m, a.value) }
        words = answers.mapNotNull { (m, a) -> if (a is Answer.Given) null else a.trouble(m.name)?.let { "${m.name}: $it" } }.joinToString("\n")
    }
    val q = query.text.toString().trim()
    val shown = all.orEmpty().filter { (only == null || it.environmentId == only) && (q.isEmpty() || it.title.contains(q, true) || it.project.contains(q, true)) }.let { if (oldest) it.sortedBy { t -> t.archivedAt } else it.sortedByDescending { t -> t.archivedAt } }
    Page(theme, "Archive", onBack, busy = all == null && there.isNotEmpty(), end = {
        IconButton(theme, Icons.More, "Filter") {
            val order = listOf(Choice<() -> Unit>({ oldest = false }, "Newest first", selected = !oldest), Choice({ oldest = true }, "Oldest first", selected = oldest))
            val from = if (machines.size < 2) emptyList() else listOf(Choice<() -> Unit>({ only = null }, "All machines", selected = only == null)) + machines.map { m -> Choice({ only = m.environmentId }, m.name, selected = only == m.environmentId) }
            overlays.choose("Show", order + from, find = false) { it() }
        }
    }) {
        item("find") { TextField(theme, query, "Search the archive", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Icons.Search) }
        if (words.isNotEmpty()) item("words") { PageWords(theme, words, bad = true) }
        if (all == null && there.isEmpty()) item("away") { PageWords(theme, "No machine is there yet.") }
        if (all != null && shown.isEmpty()) item("none") { PageWords(theme, if (q.isEmpty()) "Nothing is archived." else "Nothing by that name.") }
        items(shown, { "${it.environmentId}/${it.id}" }) { t ->
            val sub = listOf(t.project, if (machines.size > 1) t.machine else "", day(t.archivedAt)).filter { it.isNotEmpty() }.joinToString(" · ")
            fun act(type: String, done: String) = overlays.launch {
                val m = machines.first { it.environmentId == t.environmentId }
                val no = order(m, type, t.id)
                overlays.toast(no ?: done)
                if (no == null) all = all?.minus(t)
            }
            ListRow(theme, t.title.ifEmpty { "Thread" }, sub = sub, onClick = { onOpen(t) }) {
                Row {
                    IconButton(theme, Icons.Undo, "Restore") { act("thread.unarchive", "Restored") }
                    IconButton(theme, Icons.Trash, "Delete") { overlays.confirm("Delete this thread?", "${t.title.ifEmpty { "It" }} is gone for good, on ${t.machine} too.", "Delete") { act("thread.delete", "Deleted") } }
                }
            }
        }
        item("end") { Column { if (all != null && shown.isNotEmpty()) PageWords(theme, if (shown.size == 1) "1 thread" else "${shown.size} threads") } }
    }
}

private fun day(iso: String): String = runCatching { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(LocalDate.parse(iso.take(10))) }.getOrDefault("")
