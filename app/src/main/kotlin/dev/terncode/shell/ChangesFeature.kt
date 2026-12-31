package dev.terncode.shell

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.Chip
import dev.terncode.design.components.Text
import dev.terncode.design.components.IconButton
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.choose
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.diff.Patch
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.review.ChangesScreen
import dev.terncode.feature.review.ChangesState
import dev.terncode.feature.review.FileFilter
import dev.terncode.feature.review.FileFolds
import dev.terncode.feature.review.PatchJump
import dev.terncode.feature.review.RepositoryGroup
import dev.terncode.feature.review.changedFiles
import dev.terncode.live.Backend
import dev.terncode.live.ChangesPart
import dev.terncode.live.LiveChanges
import dev.terncode.nav.Destination

/** What a thread has changed, by parts; comments at lines go with its next message as T3's review-comment records. */
internal class ChangesFeature(private val app: AppModel) : Feature {
    /** Of the screens on the stack: an activity that is made anew asks for nothing. */
    private val open = HashMap<Destination.Changes, Opened>()

    /** [drafts]: the comments of the thread's draft, which stay drawn under their lines. */
    private class Opened(val source: LiveChanges, val drafts: ReviewDrafts)

    /** The part picked last, by thread, while the app runs (T3 reviewState); none opens on Changes, the branch range. */
    private val picks = HashMap<ThreadKey, ChangesPart>()

    /** The last diffs read, by thread and section, shown at once and while the machine is away (T3 reviewState: 8). */
    private val kept = object : LinkedHashMap<Pair<ThreadKey, String>, Patch>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<ThreadKey, String>, Patch>?) = size > KEPT
    }

    /** Files marked as viewed, by thread and section, as T3's review state keeps them while the app runs. */
    private val viewed = HashMap<Pair<ThreadKey, String>, SnapshotStateMap<String, Boolean>>()

    /** Files folded or opened by hand, by thread and section (T3 reviewState `expandedFileIds`). */
    private val folds = HashMap<Pair<ThreadKey, String>, FileFolds>()

    /** The file to bring up once its turn is read, by thread. */
    private val aims = HashMap<ThreadKey, Pair<ChangesPart.Turn, String>>()

    /** The review of a thread at a file of one turn (T3 ReviewSheet `turnCount` and `path`, bd8b92385). */
    fun openAt(environmentId: String, threadId: String, turn: ChangesPart.Turn, path: String) {
        val key = ThreadKey(environmentId, threadId)
        val to = Destination.Changes(environmentId, threadId)
        picks[key] = turn
        aims[key] = turn to path
        open[to]?.source?.pick(turn)
        app.stack.push(to)
    }

    private fun aimed(key: ThreadKey, part: ChangesPart, patch: Patch, jump: PatchJump) {
        val (turn, path) = aims[key] ?: return
        if ((part as? ChangesPart.Turn)?.number != turn.number) return
        aims.remove(key)
        val at = patch.files.indexOfFirst { it.path == path }.let { i -> if (i >= 0) i else patch.files.indices.singleOrNull { patch.files[it].path.endsWith("/$path") } ?: return }
        jump.file = at
    }

    @Composable
    override fun Screen(theme: Theme, at: Destination, onBack: () -> Unit) {
        val to = at as? Destination.Changes ?: return
        val backend = app.phone?.backend ?: return
        val overlays = app.overlays ?: return
        val context = LocalContext.current
        val key = ThreadKey(to.environmentId, to.threadId)
        val here = remember(to) { open.getOrPut(to) { Opened(opening(backend, key), ReviewDrafts(backend.contexts, key)) } }
        DisposableEffect(to) { onDispose { if (app.stack.staying.none { it.value == to }) open.remove(to)?.let { it.source.close(); it.drafts.close() } } }
        val source = here.source
        val state by source.state.collectAsState()
        val part by source.part.collectAsState()
        val patch = (state as? ChangesState.Here)?.patch
        val filter = remember(to) { ReviewPrefs.filter(context) }
        LaunchedEffect(part) {
            filter.only = null
            kept[key to sectionOf(part).first]?.let { source.seed(part, it) }
        }
        LaunchedEffect(patch) { if (patch != null) kept[key to sectionOf(part).first] = patch }
        val jump = remember(to) { PatchJump() }
        LaunchedEffect(part, patch) { if (patch != null) aimed(key, part, patch, jump) }
        val section = key to sectionOf(part).first
        val marks = remember(section) { viewed.getOrPut(section) { mutableStateMapOf() } }
        val extras = remember(patch, part, here, filter, marks, context, overlays) {
            patch?.let {
                // As T3's sheet: Comment puts it into the thread's draft at once.
                NoteExtras(it, here.drafts, overlays, part, marks, filter, { t -> context.copyText(t) { w -> overlays.toast(w) } }) { f, a, b, before, done ->
                    overlays.reviewComment(app, key, f, a, b, before?.body.orEmpty(), done)
                }
            }
        }
        ChangesScreen(
            theme, source, "Review changes", extras,
            head = { Tools(theme, key, source, overlays, patch, filter, jump, extras) },
            filter = filter, jump = jump, folds = folds.getOrPut(section) { FileFolds() }, onBack = onBack,
        )
    }

    private fun opening(backend: Backend, key: ThreadKey): LiveChanges =
        (picks[key] ?: ChangesPart.Branch).let { LiveChanges(backend, key, it, ChangesPart.Thread.takeIf { _ -> it != ChangesPart.Thread }) }

    /** The part shown, the changed files, and what to hide. */
    @Composable
    private fun Tools(theme: Theme, key: ThreadKey, source: LiveChanges, overlays: Overlays, patch: Patch?, filter: FileFilter, jump: PatchJump, extras: NoteExtras?) {
        val part by source.part.collectAsState()
        val turns by source.turns.collectAsState()
        val refs by source.branchRefs.collectAsState()
        val groups by source.repositories.collectAsState()
        val stale by source.stale.collectAsState()
        Column {
            stale?.let { why -> Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text("${why.trimEnd('.')} · showing the last diff read", Type.labelM, theme.status.warning, Modifier.weight(1f), maxLines = 3)
                Button(theme, "Retry", small = true) { source.load() }
            } }
            (part as? ChangesPart.Turn)?.let { p -> turns.firstOrNull { it.number == p.number }?.unlisted }?.takeIf { it.isNotEmpty() }?.let {
                Text("This turn's changes in ${it.joinToString()} cannot be listed.", Type.labelM, theme.text.secondary, Modifier.padding(start = 16.dp, end = 16.dp, top = 6.dp))
            }
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                // Named by what it is compared with, as T3 does.
                val base = refs?.takeIf { part == ChangesPart.Branch && " ... " in it }?.substringBefore(" ... ")
                Chip(theme, if (base == null) part.title else "${part.title} vs $base", icon = Icons.ChevronDown) {
                    val fixed = listOf(
                        Choice<ChangesPart>(ChangesPart.Branch, ChangesPart.Branch.title, refs ?: "Its branch against the base", Icons.Branch, part == ChangesPart.Branch),
                        Choice<ChangesPart>(ChangesPart.Uncommitted, ChangesPart.Uncommitted.title, "Staged, unstaged, and untracked files", Icons.Pencil, part == ChangesPart.Uncommitted),
                        Choice<ChangesPart>(ChangesPart.Thread, ChangesPart.Thread.title, "Everything its turns changed", Icons.Thought, part == ChangesPart.Thread),
                    )
                    overlays.choose("Show", fixed + turns.map { t -> Choice<ChangesPart>(t, t.title, (listOf(if (t.files == 1) "1 file changed" else "${t.files} files changed") + listOfNotNull(t.repositories.takeIf { it.isNotEmpty() }?.joinToString())).joinToString(" · "), Icons.Clock, t.number == (part as? ChangesPart.Turn)?.number) }) {
                        picks[key] = it
                        source.pick(it)
                    }
                }
                if (patch != null && patch.files.size > 1) Chip(theme, "${patch.files.size} files", icon = Icons.File) {
                    overlays.changedFiles(patch, filter.hidden(patch) { f -> extras?.isRead(f) }, { f -> extras?.isRead(f) }, jump)
                }
                Spacer(Modifier.weight(1f))
                IconButton(theme, Icons.More, "Review options") {
                    val all = listOfNotNull(
                        Choice(4, "Repository", filter.only?.name ?: "All repositories", Icons.Folder).takeIf { groups.isNotEmpty() },
                        Choice(0, "Refresh current diff", icon = Icons.Refresh),
                        Choice(3, "Word wrap", selected = filter.wrap),
                        Choice(1, "Hide test files", selected = filter.hideTests),
                        Choice(2, "Hide viewed files", selected = filter.hideViewed),
                    )
                    overlays.choose("Review", all, find = false) {
                        when (it) {
                            0 -> source.load()
                            1 -> filter.hideTests(!filter.hideTests)
                            3 -> filter.wrap(!filter.wrap)
                            4 -> overlays.choose("Repository", listOf(Choice<RepositoryGroup?>(null, "All repositories", selected = filter.only == null)) + groups.map { g -> Choice<RepositoryGroup?>(g, g.name, g.folder.ifEmpty { null }, Icons.Folder, g == filter.only) }) { g -> filter.only = g }
                            else -> filter.hideViewed(!filter.hideViewed)
                        }
                    }
                }
            }
        }
    }

    @Composable
    override fun ScopeList(theme: Theme) = Unit

    private companion object {
        const val KEPT = 8
    }
}
