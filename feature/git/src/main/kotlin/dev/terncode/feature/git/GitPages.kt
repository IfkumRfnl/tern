package dev.terncode.feature.git

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import dev.terncode.design.components.TextField
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.CardGroup
import dev.terncode.design.components.HeaderPlace
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.ListRow
import dev.terncode.design.components.OpensEnd
import dev.terncode.design.components.SectionHeader
import dev.terncode.design.components.Text
import dev.terncode.design.components.TextArea
import dev.terncode.design.components.divider
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.Overlays
import dev.terncode.design.page.Choice
import dev.terncode.design.page.Page
import dev.terncode.design.page.PageFailed
import dev.terncode.design.page.PageWords
import dev.terncode.design.page.ask
import dev.terncode.design.page.choose
import dev.terncode.design.press.PressLook
import dev.terncode.design.press.tap
import dev.terncode.design.press.tapToggle
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type

/** [go] gets whether a new branch is wanted; asked only when it would go to the default branch. */
private fun askDefault(overlays: Overlays, s: GitStatus, action: GitAction, go: (Boolean) -> Unit) {
    if (!s.isDefault || action == GitAction.Commit || action == GitAction.Pull) return go(false)
    overlays.choose(
        "${s.label(action)} on ${s.branch}?",
        listOf(
            Choice(true, "On a new branch instead", "${s.branch} stays as it is", Icons.Branch),
            Choice(false, "Yes, on ${s.branch}", "It is the default branch", Icons.ArrowUp),
        ),
    ) { go(it) }
}

@Composable
fun GitPage(theme: Theme, m: GitModel, overlays: Overlays, onCommit: () -> Unit, onBranches: () -> Unit, onReview: () -> Unit, onFolder: (String) -> Unit, onPull: (String) -> Unit, onBack: () -> Unit) {
    val s = m.status
    fun go(action: GitAction) {
        if (s != null) askDefault(overlays, s, action) { other -> if (other) m.onNewBranch(action) else m.run(action) }
    }
    val next = s?.next?.takeIf { m.doing == null }
    Page(
        theme, s?.title ?: "Git", onBack, busy = m.doing != null || (s == null && m.trouble.isEmpty()),
        end = { IconButton(theme, Icons.Refresh, "Read again") { m.refresh() } },
        foot = if (s == null || next == null) null else {
            {
                Button(theme, s.label(next), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), ButtonKind.Primary, if (next == GitAction.Pull) Icons.ArrowDown else if (s.hasChanges) Icons.Check else Icons.ArrowUp) {
                    if (s.hasChanges) onCommit() else go(next)
                }
            }
        },
    ) {
        if (s == null) {
            item("wait") { if (m.trouble.isEmpty()) PageWords(theme, "Loading…") else PageFailed(theme, m.trouble) { m.refresh() } }
            return@Page
        }
        item("summary") { PageWords(theme, m.doing?.let { "$it…" } ?: s.summary) }
        if (m.failed.isNotEmpty() && m.doing == null) item("failed") { PageWords(theme, m.failed, bad = true) }
        if (m.output.isNotEmpty()) item("output") {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) { m.output.takeLast(40).forEach { Text(it, Type.codeS, theme.text.secondary) } }
        }
        if (!s.isRepo) {
            item("init") {
                Button(theme, "Make it a git repository", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), icon = Icons.Branch, enabled = m.doing == null) { m.init() }
            }
            return@Page
        }
        if (m.linked.isNotEmpty()) item("linked") {
            SectionHeader(theme, "Linked pull requests", place = HeaderPlace.Group)
            CardGroup(theme) {
                m.linked.forEachIndexed { i, p ->
                    val icon = when (p.phase) {
                        "merged" -> Icons.Merged
                        "closed" -> Icons.Close
                        "draft" -> Icons.Pencil
                        else -> Icons.PullRequest
                    }
                    Act(theme, p.title, p.subtitle, icon, true, i > 0) { onPull(p.url) }
                }
            }
        }
        item("actions") {
            CardGroup(theme, Modifier.padding(top = 6.dp)) {
                val free = m.doing == null
                Act(theme, "Commit", s.whyNoCommit ?: "${count(s.files.size, "file")}, +${s.added} −${s.removed}", Icons.Check, free && s.whyNoCommit == null, false, onClick = onCommit)
                Act(theme, "Push", s.whyNoPush ?: "${count(s.ahead, "commit")} ahead", Icons.ArrowUp, free && s.whyNoPush == null) { go(GitAction.Push) }
                val pull = s.openPull
                if (pull != null) Act(theme, "${s.term} #${pull.number}", pull.title, Icons.PullRequest, true) { onPull(pull.url) }
                else Act(theme, "Create ${s.term}", s.whyNoPull ?: "With the commits of ${s.branch}", Icons.PullRequest, free && s.whyNoPull == null) { go(GitAction.CreatePull) }
                if (s.behind > 0) Act(theme, "Pull", "${count(s.behind, "commit")} behind", Icons.ArrowDown, free) { m.run(GitAction.Pull) }
            }
        }
        item("more") {
            CardGroup(theme, Modifier.padding(top = 14.dp)) {
                Act(theme, "Review changes", "What is not committed, the branch, each turn", Icons.File, true, false, onClick = onReview)
                Act(theme, "Branches and worktrees", "Switch, make one, move to a worktree", Icons.Branch, m.doing == null) { onBranches() }
            }
        }
        if (m.beside.isNotEmpty() || m.others.isNotEmpty()) item("beside") {
            SectionHeader(theme, "Repositories", place = HeaderPlace.Group)
            CardGroup(theme) {
                val all = m.beside
                val shown = if (m.showsAll) all else all.take(ThreadRepositories.VISIBLE)
                shown.forEachIndexed { i, b ->
                    val leave: (() -> Unit)? = if (b.isPinned) ({ m.leave(b) }) else null
                    Act(theme, b.name, m.lines[b.path] ?: "Checking status", Icons.Folder, m.doing == null, i > 0, leave) { onFolder(b.path) }
                }
                if (all.size > ThreadRepositories.VISIBLE) Act(theme, if (m.showsAll) "Show fewer" else "Show ${all.size - shown.size} more", null, Icons.ChevronDown, true) { m.showsAll = !m.showsAll }
                if (m.others.isNotEmpty()) Act(theme, "Other repositories…", if (m.addsWorktree) "Add a worktree of a tracked repository" else "Add a tracked repository to this thread", Icons.Plus, m.doing == null, all.isNotEmpty()) {
                    overlays.choose("Other repositories", m.others.map { Choice(it, it.name, it.path, Icons.Folder) }) { m.join(it) }
                }
            }
        }
        item("where") {
            SectionHeader(theme, "Folder", place = HeaderPlace.Group)
            PageWords(theme, m.folder)
        }
    }
}

/** [leave]: takes it out of the thread. */
@Composable
private fun Act(theme: Theme, title: String, sub: String?, icon: IconShape, on: Boolean, line: Boolean = true, leave: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        (if (on) Modifier.tap(theme, onClick = onClick) else Modifier).then(if (line) Modifier.divider(theme, 48.dp) else Modifier)
            .fillMaxWidth().defaultMinSize(minHeight = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, if (on) theme.text.secondary else theme.text.tertiary)
        Column(Modifier.weight(1f)) {
            Text(title, Type.bodyM, if (on) theme.text.primary else theme.text.tertiary, maxLines = 1)
            if (sub != null) Text(sub, Type.labelM, theme.text.tertiary, maxLines = 2)
        }
        if (leave != null) IconButton(theme, Icons.Close, "Remove $title from this thread", size = 18.dp, onClick = leave)
        if (on) OpensEnd(theme)
    }
}

@Composable
fun CommitPage(theme: Theme, m: GitModel, overlays: Overlays, onBack: () -> Unit) {
    val s = m.status
    val text = rememberTextFieldState(m.message)
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.collect { m.message = it } }
    val files = s?.files.orEmpty()
    val picked = files.filter { it.path !in m.left }
    fun go(action: GitAction, newBranch: Boolean) {
        m.run(action, m.message, newBranch, if (picked.size == files.size) null else picked.map { it.path })
        onBack()
    }
    Page(
        theme, "Commit", onBack,
        foot = {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                val on = picked.isNotEmpty() && m.doing == null
                val next = s?.next?.takeIf { it == GitAction.CommitPush || it == GitAction.CommitPushPull }
                if (on) IconButton(theme, Icons.Branch, "Commit on a new branch") { go(GitAction.Commit, true) }
                Button(theme, "Commit", Modifier.weight(1f), if (next == null) ButtonKind.Primary else ButtonKind.Secondary, enabled = on) { go(GitAction.Commit, false) }
                if (next != null && s != null) Button(theme, if (next == GitAction.CommitPush) "And push" else "And open ${s.term}", Modifier.weight(1f), ButtonKind.Primary, enabled = on) {
                    askDefault(overlays, s, next) { go(next, it) }
                }
            }
        },
    ) {
        item("message") {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
                TextArea(theme, text, "What changed")
                Text("Left empty, T3 writes it.", Type.labelM, theme.text.tertiary)
            }
        }
        if (files.isEmpty()) {
            item("none") { PageWords(theme, "Nothing has changed.") }
            return@Page
        }
        item("head") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text("${picked.size} of ${files.size} · +${picked.sumOf { it.added }} −${picked.sumOf { it.removed }}", Type.labelM, theme.text.secondary, Modifier.weight(1f))
                Button(theme, if (m.left.isEmpty()) "None" else "All", small = true) { if (m.left.isEmpty()) m.left.addAll(files.map { it.path }) else m.left.clear() }
            }
        }
        items(files, { it.path }) { f ->
            val on = f.path !in m.left
            Row(
                Modifier.tapToggle(theme, on, PressLook()) { if (it) m.left.remove(f.path) else m.left.add(f.path) }.fillMaxWidth().defaultMinSize(minHeight = 52.dp).padding(horizontal = 20.dp, vertical = 6.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) {
                Icon(if (on) Icons.Check else Icons.Dot, if (on) theme.accent.text else theme.text.tertiary, size = 18.dp)
                Column(Modifier.weight(1f)) {
                    Text(f.path.substringAfterLast('/'), Type.bodyM, if (on) theme.text.primary else theme.text.secondary, maxLines = 1)
                    val at = f.path.substringBeforeLast('/', "")
                    if (at.isNotEmpty()) Text(at, Type.labelM, theme.text.tertiary, maxLines = 1)
                }
                Text("+${f.added}", Type.labelM, theme.code.diff.addText)
                Text("−${f.removed}", Type.labelM, theme.code.diff.delText)
            }
        }
    }
}

@Composable
fun BranchesPage(theme: Theme, m: GitModel, overlays: Overlays, onBack: () -> Unit, onMoved: () -> Unit) {
    val find = rememberTextFieldState()
    LaunchedEffect(m) {
        m.findBranches("")
        m.readBranches()
        snapshotFlow { find.text.toString() }.collectLatest {
            if (it.isNotEmpty()) delay(200)
            m.findBranches(it)
        }
    }
    val current = m.status?.branch
    Page(
        theme, "Branches and worktrees", onBack, busy = m.doing != null || m.branches == null,
        foot = {
            Column {
            TextField(theme, find, "Find a branch", Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), Icons.Search)
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
                Button(theme, "New branch", Modifier.weight(1f), icon = Icons.Branch, enabled = m.doing == null) {
                    overlays.ask("New branch", "Its name", "Make and switch", about = "From ${current ?: "here"}. A name without a folder gets feature/ before it.") { m.create(it) }
                }
                Button(theme, "New worktree", Modifier.weight(1f), icon = Icons.Fork, enabled = m.doing == null) {
                    overlays.choose("Start the worktree from", m.branches.orEmpty().map { Choice(it.name, it.name, selected = it.name == current) }) { base ->
                        overlays.ask("New worktree", "Its branch", "Make it", about = "From $base. This thread moves there.") { m.makeWorktree(base, it, onMoved) }
                    }
                }
            }
            }
        },
    ) {
        if (m.doing != null) item("doing") { PageWords(theme, "${m.doing}…") }
        if (m.failed.isNotEmpty() && m.doing == null) item("failed") { PageWords(theme, m.failed, bad = true) }
        val all = m.branches
        if (all == null) item("wait") { PageWords(theme, "Loading…") }
        else if (all.isEmpty()) item("none") { PageWords(theme, if (find.text.isBlank()) "No branches here yet." else "No branch by that name.") }
        items(all.orEmpty(), { it.name }) { b ->
            val elsewhere = b.worktree != null && !same(b.worktree, m.folder) && !b.isCurrent
            val on = !elsewhere && !b.isCurrent && m.doing == null
            ListRow(
                theme, b.name, icon = Icons.Branch, sub = if (b.isCurrent) "Here" else if (elsewhere) "In another worktree" else if (b.isDefault) "Default branch" else null,
                onClick = if (on) ({ m.switch(b.name) }) else null,
            ) { if (b.isCurrent) Icon(Icons.Check, theme.accent.text, size = 18.dp) }
        }
        if (m.moreBranches != null) item("more") { Button(theme, "Show more", Modifier.fillMaxWidth().padding(16.dp)) { m.readBranches(more = true) } }
    }
}

private fun same(a: String, b: String) = a.replace('\\', '/').trimEnd('/').equals(b.replace('\\', '/').trimEnd('/'), ignoreCase = a.getOrNull(1) == ':')
