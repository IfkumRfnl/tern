// How a guide is shown follows T3 Code apps/mobile/src/features/pull-requests/guide and packages/client-runtime/src/reviewGuideTour.ts
// at 58a4e59 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.divider
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.here
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.diff.LineKind
import dev.terncode.diff.PatchFile
import dev.terncode.feature.prose.Prose
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement

@Immutable
data class Excerpt(val path: String, val old: Boolean, val from: Int, val to: Int, val caption: String)

@Immutable
data class GuideNote(val mark: String, val path: String, val line: Int, val title: String, val body: String)

@Immutable
data class Stop(val title: String, val summary: String, val attention: Pair<String, String>?, val excerpts: List<Excerpt>, val files: List<Pair<String, String>>, val notes: List<GuideNote>, val questions: List<String>) {
    val paths: List<String> get() = (excerpts.map { it.path } + files.map { it.first }).distinct()
}

@Immutable
data class Guide(val head: String, val at: String, val stops: List<Stop>)

/** [stale]: written for an older state of the change. */
@Immutable
data class GuideState(val guide: Guide?, val running: Boolean, val stale: Boolean, val failure: String) {
    companion object {
        private val KINDS = mapOf("tradeoff" to "A tradeoff to weigh", "contract" to "A contract to check", "product" to "A product call", "risk" to "A risk to judge", "accessibility" to "An accessibility call")

        fun of(v: JsonElement): GuideState {
            val g = v["guide"]
            val now = v.text("currentHeadSha")
            val run = v["run"]
            val guide = g.text("headSha")?.let { Guide(it, g.words("generatedAt"), g.list("stops").map(::stop)) }
            return GuideState(guide, run.text("_tag") == "Running", guide != null && now != null && guide.head != now, if (run.text("_tag") == "Failed" && run.text("headSha") == now) run.words("detail") else "")
        }

        private fun stop(s: JsonElement) = Stop(
            s.words("title"), s.words("summary"),
            s["attention"].let { a -> KINDS[a.text("kind")]?.let { it to a.words("note") } },
            s.list("excerpts").map { Excerpt(it.words("path"), it.text("side") == "old", (it.long("start") ?: 1).toInt(), (it.long("end") ?: 1).toInt(), it.words("caption")) },
            s.list("files").map { it.words("path") to it.words("note") },
            s.list("notes").mapIndexed { i, n -> GuideNote(if (i < 26) ('A' + i).toString() else (i + 1).toString(), n.words("path"), (n.long("line") ?: 1).toInt(), n.words("title"), n.words("body")) },
            s.list("questions").mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content },
        )
    }
}

/** The tour of one pull request, if the machine writes such. Main thread. */
@Stable
class GuideModel(private val calls: MachineCalls, private val key: PullKey) {
    var state by mutableStateOf<GuideState?>(null)
        private set
    var trouble by mutableStateOf("")
        private set
    private var starting by mutableStateOf(false)
    val running: Boolean get() = starting || trouble.isEmpty() && state?.running == true
    val isOn: Boolean get() = calls.config.value.at("settings").flag("reviewGuidesEnabled")

    suspend fun look() {
        val answer = calls.ask("pullRequests.reviewGuide", key.payload())
        trouble = said(answer, calls.name).orEmpty()
        answer.value?.let { state = GuideState.of(it) }
    }

    /** While it is written it is looked at again and again. */
    suspend fun follow() {
        while (true) {
            look()
            delay(if (running) 5_000 else 60_000)
        }
    }

    suspend fun write() {
        if (running) return
        starting = true
        val answer = calls.ask("pullRequests.generateReviewGuide", key.payload(), 60_000)
        starting = false
        trouble = said(answer, calls.name).orEmpty()
        answer.value?.let { state = GuideState.of(it) }
    }
}

/** The lines of an excerpt: with what was taken away right before them, or what came in right after. Null: not in the file. */
internal fun linesOf(f: PatchFile, e: Excerpt): IntRange? {
    fun number(i: Int) = if (e.old) f.oldNumber(i) else f.newNumber(i)
    val all = (0 until f.size).filter { number(it) in e.from..e.to }
    if (all.isEmpty()) return null
    var first = all.first()
    var last = all.last()
    val hunk = { i: Int -> f.hunks.indexOfFirst { i in it.first until it.end } }
    if (!e.old && f.kind(first) == LineKind.Added) while (first > 0 && f.kind(first - 1) == LineKind.Removed && hunk(first - 1) == hunk(first)) first--
    if (e.old && f.kind(last) == LineKind.Removed) while (last < f.size - 1 && f.kind(last + 1) == LineKind.Added && hunk(last + 1) == hunk(last)) last++
    return first..last
}

@Composable
fun GuidePage(theme: Theme, model: GuideModel, pull: PullModel, at: Int, host: PullHost, onStop: (Int) -> Unit) {
    LaunchedEffect(model) { model.follow() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val write = { scope.launch { model.write() }.let { } }
    val s = model.state
    val stop = s?.guide?.stops?.getOrNull(at)
    if (at >= 0 && stop != null) return StopPage(theme, s, stop, at, pull, host, onStop)
    Page(theme, "Guide to #${pull.key.number}", host::back, busy = s == null && model.trouble.isEmpty() || model.running) {
        item("state") {
            Column {
                val words = when {
                    !model.isOn -> "Review guides are off on this machine. They are switched on in its settings, under Labs."
                    model.running -> if (s?.guide != null) "The guide is written anew. This one can be read meanwhile." else "An agent reads the change and writes a tour of it. You can leave and come back."
                    s?.failure?.isNotEmpty() == true -> "It could not be written: ${s.failure}"
                    model.trouble.isNotEmpty() -> model.trouble
                    s == null -> "Looking for a guide…"
                    s.stale -> "The change has moved on since this guide. Its excerpts are hidden until it is written anew."
                    s.guide == null -> "A tour of the change, with the code that matters and notes on what needs a closer look."
                    else -> ""
                }
                if (words.isNotEmpty()) PageWords(theme, words, bad = model.trouble.isNotEmpty() || s?.failure?.isNotEmpty() == true)
                if (model.isOn && !model.running && s != null && (s.guide == null || s.stale || s.failure.isNotEmpty())) Button(theme, if (s.guide == null) "Write a guide" else "Write it anew", Modifier.padding(horizontal = 16.dp).fillMaxWidth(), ButtonKind.Primary) { write() }
            }
        }
        s?.guide?.let { g ->
            item("stops") {
                Column {
                    SectionHeader(theme, "Stops", count = g.stops.size.toString(), place = HeaderPlace.Group)
                    CardGroup(theme) {
                        Column {
                            g.stops.forEachIndexed { i, st ->
                                ListRow(theme, st.title, if (i > 0) Modifier.divider(theme, 16.dp) else Modifier, sub = listOf(if (st.paths.isEmpty()) "Context, no code" else if (st.paths.size == 1) "1 file" else "${st.paths.size} files", st.attention?.first.orEmpty()).filter { it.isNotEmpty() }.joinToString(" · "), onClick = { onStop(i) }) { OpensEnd(theme, "${i + 1}") }
                            }
                        }
                    }
                }
            }
            if (!model.running && !s.stale) item("again") { Button(theme, "Write it anew", Modifier.fillMaxWidth().padding(16.dp), small = true) { write() } }
        }
    }
}

@Composable
private fun StopPage(theme: Theme, s: GuideState, stop: Stop, at: Int, pull: PullModel, host: PullHost, onStop: (Int) -> Unit) {
    val patch = pull.patch.here
    LaunchedEffect(Unit) { pull.changes() }
    val missing = stop.paths.any { p -> patch?.files.orEmpty().none { it.path == p || it.oldPath == p } }
    LaunchedEffect(missing, pull.cursor, pull.busy) { if (missing && pull.cursor != null && !pull.busy && !pull.hasFailed) pull.morePages() }
    val total = s.guide?.stops?.size ?: 0
    Page(theme, "Stop ${at + 1} of $total", host::back, busy = pull.busy, foot = {
        Button(theme, if (at < total - 1) "Next: ${s.guide?.stops?.get(at + 1)?.title}" else "Read all changes", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), ButtonKind.Primary) { if (at < total - 1) onStop(at + 1) else host.changes() }
    }) {
        item("title") { Text(stop.title, Type.titleL, theme.text.primary, Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        item("summary") { Prose(theme, stop.summary, Modifier.padding(horizontal = 20.dp, vertical = 4.dp), onLink = host::link) }
        stop.attention?.let { (kind, note) ->
            item("attention") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().surface(theme.bg.raised, theme.stroke.strong, Radius.card).padding(14.dp), Arrangement.spacedBy(6.dp)) {
                    Text(kind, Type.labelL, theme.status.warning)
                    Prose(theme, note, onLink = host::link)
                }
            }
        }
        if (!s.stale) for ((i, e) in stop.excerpts.withIndex()) item("e$i") {
            val f = patch?.files?.firstOrNull { it.path == e.path || it.oldPath == e.path }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(e.path, Type.codeS, theme.text.secondary, maxLines = 1)
                if (e.caption.isNotEmpty()) Text(e.caption, Type.labelM, theme.text.secondary, Modifier.padding(top = 2.dp))
                val lines = remember(f, e) { f?.let { linesOf(it, e) } }
                if (f != null && lines != null) Code(theme, f, lines, stop.notes.filter { it.path == e.path && it.line in e.from..e.to })
                else PageWords(theme, if (pull.busy || missing && pull.cursor != null) "Loading…" else "These lines are not in the change.")
            }
        }
        if (stop.notes.isNotEmpty()) item("notes") {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
                Text("Notes on this stop", Type.labelL, theme.text.primary)
                for (n in stop.notes) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(n.mark, Type.codeS, theme.accent.text, Modifier.width(18.dp))
                    Column {
                        Text(n.title, Type.labelL, theme.text.primary)
                        Text("${n.path.substringAfterLast('/')}:${n.line}", Type.labelS, theme.text.tertiary)
                        Prose(theme, n.body, onLink = host::link)
                    }
                }
            }
        }
        if (stop.files.isNotEmpty()) item("files") {
            CardGroup(theme) { Column { stop.files.forEachIndexed { i, (path, note) -> ListRow(theme, path.substringAfterLast('/'), if (i > 0) Modifier.divider(theme, 48.dp) else Modifier, Icons.File, note.ifEmpty { path }, onClick = { openFile(pull, host, path) }) { OpensEnd(theme) } } } }
        }
        if (stop.questions.isNotEmpty()) item("questions") {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                Text("Questions to consider", Type.labelL, theme.text.primary)
                for (q in stop.questions) Prose(theme, q, onLink = host::link)
            }
        }
    }
}

@Composable
private fun Code(theme: Theme, f: PatchFile, lines: IntRange, notes: List<GuideNote>) {
    Column(Modifier.padding(top = 6.dp).fillMaxWidth().surface(theme.bg.inset, theme.stroke.subtle, Radius.card).horizontalScroll(rememberScrollState()).padding(vertical = 8.dp).width(IntrinsicSize.Max)) {
        for (i in lines.first..minOf(lines.last, lines.first + MOST)) {
            val kind = f.kind(i)
            val fill = when (kind) {
                LineKind.Added -> theme.status.success.copy(alpha = 0.12f)
                LineKind.Removed -> theme.status.danger.copy(alpha = 0.12f)
                LineKind.Same -> Color.Transparent
            }
            Row(Modifier.fillMaxWidth().drawBehind { drawRect(fill) }.padding(horizontal = 10.dp)) {
                Text((if (kind == LineKind.Removed) f.oldNumber(i) else f.newNumber(i)).toString().padStart(4), Type.codeS, theme.text.tertiary, maxLines = 1)
                Text(when (kind) { LineKind.Added -> " + "; LineKind.Removed -> " - "; LineKind.Same -> "   " }, Type.codeS, theme.text.tertiary, maxLines = 1)
                Text(f.text(i).replace("\t", "    "), Type.codeS, theme.text.primary, maxLines = 1)
                for (n in notes) if (kind != LineKind.Removed && n.line == f.newNumber(i)) Text("  ${n.mark}", Type.codeS, theme.accent.text, maxLines = 1)
            }
        }
    }
}

private const val MOST = 400
