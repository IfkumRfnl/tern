package dev.terncode.feature.pulls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.Chip
import dev.terncode.design.components.HairlineProgress
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Loaded
import dev.terncode.design.page.PageFailed
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.choose
import dev.terncode.design.page.here
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchFile
import dev.terncode.feature.review.AllHidden
import dev.terncode.feature.review.FileFilter
import dev.terncode.feature.review.FileReader
import dev.terncode.feature.review.PatchExtras
import dev.terncode.feature.review.PatchJump
import dev.terncode.feature.review.PatchView
import dev.terncode.feature.review.changedFiles

/** The lines of a pull request, with what was said at them. A tap on a line writes; a long press begins a stretch that the next tap ends. */
@Stable
private class PullExtras(
    private val model: PullModel, private val pull: Pull, private val patch: Patch, private val overlays: Overlays, private val host: PullHost, private val filter: FileFilter,
) : PatchExtras {
    private var held by mutableStateOf<Pair<Int, Int>?>(null)

    /** By file and line. */
    private val talks: Map<Pair<Int, Int>, List<Talk>> by derivedStateOf {
        model.activity.here?.talks.orEmpty().filter { it.path.isNotEmpty() && it.line > 0 && !it.outdated }.mapNotNull { t -> placeOf(t)?.let { it to t } }.groupBy({ it.first }, { it.second })
    }

    private fun placeOf(t: Talk): Pair<Int, Int>? {
        val f = patch.files.indexOfFirst { it.path == t.path || it.oldPath == t.path }
        if (f < 0) return null
        val file = patch.files[f]
        val line = (0 until file.size).firstOrNull { (if (t.left) file.oldNumber(it) else file.newNumber(it)) == t.line } ?: return null
        return f to line
    }

    override fun isRead(file: PatchFile): Boolean? = if (pull.marksFiles) model.viewed[file.path] == true else null
    override fun read(file: PatchFile, on: Boolean) {
        model.mark(file, on)
        if (on) filter.marked(file.path)
    }
    override val canComment: Boolean get() = pull.canSpeakAtLines

    override fun tap(file: Int, line: Int) {
        val from = held
        held = null
        val start = from?.takeIf { it.first == file && pull.canStretch }?.second
        val (a, b) = if (start == null) null to line else minOf(start, line) to maxOf(start, line)
        val d = model.drafts.firstOrNull { it.file == file && it.line == b } ?: LineDraft(file, b, a, "")
        write(if (a == null || a == b) "Comment" else "Comment on ${b - a + 1} lines", "Add", d)
    }

    private fun write(title: String, action: String, d: LineDraft) = overlays.write(model, host.avatars, Writing(title, "Your comment", action, null, d.body, "It is sent with your review.", mayBeEmpty = d.body.isNotEmpty(), local = true) { t, then ->
        model.draft(d, t)
        then(null)
    })

    /** A stretch of lines from here, or the line's copy. */
    override fun hold(file: Int, line: Int) {
        val all = listOfNotNull(
            Choice(0, "Comment on lines from here", "Then tap the last one", Icons.Compose).takeIf { pull.canSpeakAtLines && pull.canStretch },
            Choice(1, "Copy line", icon = Icons.Copy),
            // T3 PullRequestControls: the agent is asked about the file in view.
            Choice(2, "Ask the agent about this file", patch.files[file].path, Icons.Agents),
        )
        overlays.choose("Line", all, find = false) { what ->
            if (what == 1) return@choose host.copy(patch.files[file].text(line).removeSuffix("\r"))
            if (what == 2) return@choose agentMenu(model, pull, overlays, host, patch.files[file].path)
            held = file to line
            overlays.toast("Now tap the last line")
        }
    }

    override fun isHeld(file: Int, line: Int): Boolean = held == file to line

    override fun has(file: Int, line: Int): Boolean = model.drafts.any { it.file == file && it.line == line } || talks.containsKey(file to line)

    @Composable
    override fun Below(theme: Theme, file: Int, line: Int) {
        for (t in talks[file to line].orEmpty()) TalkCard(theme, t, pull, model, overlays, host, atLine = true)
        for (d in model.drafts.filter { it.file == file && it.line == line }) Column(Modifier.padding(horizontal = 16.dp, vertical = 5.dp).fillMaxWidth().surface(theme.accent.subtle, radius = Radius.card).padding(14.dp), Arrangement.spacedBy(8.dp)) {
            Text(d.body, Type.bodyM, theme.text.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(theme, "Edit", small = true) { write("Comment", "Save", d) }
                Button(theme, "Remove", kind = ButtonKind.Quiet, small = true) { model.draft(d, "") }
            }
        }
    }
}

@Composable
fun PullChanges(theme: Theme, model: PullModel, overlays: Overlays, given: PullHost) {
    val host = pageHost(given, model.pull.here)
    LaunchedEffect(model) { model.changes() }
    val pull = model.pull.here
    val filter = remember(model) { host.filter() }
    val jump = remember(model) { PatchJump() }
    LaunchedEffect(model, model.patch, model.busy) { anchorFile(model, jump) }
    val isRead = { f: PatchFile -> if (pull?.marksFiles == true) model.viewed[f.path] == true else null }
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, "Changes of #${model.key.number}", onBack = host::back, end = {
            IconButton(theme, Icons.More, "Review options") { options(model, pull, overlays, filter) }
        })
        HairlineProgress(theme, model.busy)
        model.patch.here?.takeIf { it.files.size > 1 }?.let { p ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                Chip(theme, "${p.files.size} files", icon = Icons.File) { overlays.changedFiles(p, filter.hidden(p, isRead), isRead, jump) }
            }
        }
        if (model.isOld) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Text("It has changed since you read it.", Type.labelM, theme.status.warning, Modifier.weight(1f))
            Button(theme, "Read it again", small = true, enabled = !model.busy) { model.readAgain() }
        }
        when (val p = model.patch) {
            Loaded.Waiting -> PageWords(theme, "Loading…", Modifier.weight(1f))
            is Loaded.Failed -> Column(Modifier.weight(1f)) { PageFailed(theme, p.words) { model.changes() } }
            is Loaded.Here -> if (p.value.isEmpty) PageWords(theme, "Nothing to show.", Modifier.weight(1f)) else {
                val extras = remember(p.value, pull) { pull?.let { PullExtras(model, it, p.value, overlays, host, filter) } }
                val hidden = filter.hidden(p.value, isRead)
                val reader: FileReader? = remember(model, pull?.canDiff) { if (pull?.canDiff == true) model.reader() else null }
                PatchView(theme, p.value, Modifier.weight(1f), extras = extras, hidden = hidden, jump = jump, empty = { AllHidden(theme, filter, p.value, isRead) }, wrap = filter.wrap, contents = reader, end = {
                    Column(Modifier.padding(16.dp), Arrangement.spacedBy(8.dp)) {
                        if (model.cursor != null) Button(theme, "Load more files", Modifier.fillMaxWidth(), enabled = !model.busy) { model.morePages() }
                        for (path in model.withheld) Button(theme, "Load ${path.substringAfterLast('/')}", Modifier.fillMaxWidth(), small = true, enabled = !model.busy) { model.withheld(path) }
                    }
                })
            }
        }
        if (pull != null && pull.canReview.isNotEmpty()) Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 16.dp, vertical = 10.dp)) {
            val n = model.drafts.size
            Button(theme, if (n == 0) "Review" else if (n == 1) "Review, 1 comment" else "Review, $n comments", Modifier.weight(1f), ButtonKind.Primary, enabled = !model.busy) { review(model, pull, overlays, host, host::back) }
        }
    }
}

/** As T3's review menu: read the lines anew, and which files to hide. */
private fun options(model: PullModel, pull: Pull?, overlays: Overlays, filter: FileFilter) {
    val all = listOfNotNull(
        Choice(0, "Refresh diff", icon = Icons.Refresh),
        Choice(3, "Word wrap", selected = filter.wrap),
        Choice(1, "Hide test files", selected = filter.hideTests),
        Choice(2, "Hide viewed files", selected = filter.hideViewed).takeIf { pull?.marksFiles == true },
    )
    overlays.choose("Review", all, find = false) {
        when (it) {
            0 -> model.readAgain()
            1 -> filter.hideTests(!filter.hideTests)
            3 -> filter.wrap(!filter.wrap)
            else -> filter.hideViewed(!filter.hideViewed)
        }
    }
}
