package dev.terncode.feature.review

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.TopBar
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icon
import dev.terncode.design.icons.Icons
import dev.terncode.design.press.tap
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline
import dev.terncode.diff.FileChange
import dev.terncode.diff.LineKind
import dev.terncode.diff.NoteKind
import dev.terncode.diff.Patch
import dev.terncode.diff.PatchFile
import dev.terncode.diff.Row as DiffRow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.runtime.snapshotFlow

/** What a screen adds to a patch: marks of files that were read, words under lines, a way to write them. */
@Stable
interface PatchExtras {
    /** Null: files are not marked. */
    fun isRead(file: PatchFile): Boolean? = null
    fun read(file: PatchFile, on: Boolean) = Unit

    /** Whether a line can be spoken about. */
    val canComment: Boolean get() = false

    /** A tap on a line. [line] counts through the file's lines. */
    fun tap(file: Int, line: Int) = Unit

    /** A long press on it: a stretch begins here. */
    fun hold(file: Int, line: Int) = Unit

    /** Whether the stretch that was begun holds the line. */
    fun isHeld(file: Int, line: Int): Boolean = false

    /** Below the line; most have nothing. */
    fun has(file: Int, line: Int): Boolean = false

    @Composable
    fun Below(theme: Theme, file: Int, line: Int) = Unit
}

/** The changes of a thread: every file with its lines, the file's head stays while its lines are read. */
@Composable
fun ChangesScreen(
    theme: Theme, source: ChangesSource, title: String, extras: PatchExtras? = null, head: (@Composable () -> Unit)? = null, foot: (@Composable () -> Unit)? = null,
    filter: FileFilter? = null, jump: PatchJump? = null, folds: FileFolds? = null, onBack: () -> Unit,
) {
    val state by source.state.collectAsState()
    LaunchedEffect(source) { source.load() }
    val list = rememberLazyListState()
    val here = state as? ChangesState.Here
    Column(Modifier.fillMaxSize().surface(theme.bg.base).windowInsetsPadding(WindowInsets.statusBars)) {
        TopBar(theme, title, line = { list.canScrollBackward }, onBack = onBack, end = here?.let { h -> { Counts(theme, h.patch.added, h.patch.removed, Modifier.padding(end = 12.dp)) } })
        if (head != null) head()
        when (val s = state) {
            ChangesState.Loading -> Words(theme, "Loading…", Modifier.weight(1f))
            is ChangesState.Failed -> Failed(theme, s.words, Modifier.weight(1f), source::load)
            is ChangesState.Here -> if (s.patch.isEmpty) Words(theme, "Nothing has changed", Modifier.weight(1f)) else {
                val isRead = { f: PatchFile -> extras?.isRead(f) }
                val hidden = filter?.hidden(s.patch, isRead).orEmpty()
                // T3 ReviewNotice: said before the first file and not only after the last.
                if (s.patch.isCut) Text("Partial diff: the machine sent only the first part, the changes are too large.", Type.labelM, theme.status.warning, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
                PatchView(theme, s.patch, Modifier.weight(1f), list, extras, hidden = hidden, jump = jump, empty = filter?.let { f -> { AllHidden(theme, f, s.patch, isRead) } }, wrap = filter?.wrap == true, folds = folds, source = source)
            }
        }
        if (foot != null) foot()
    }
}

/** Files after those on the screen that are read before they come, and the most that one question asks for. */
private const val AHEAD = 3
private const val GROUP = 32

/** T3's empty state when the filter leaves no file: what is hidden, and the way back. */
@Composable
fun AllHidden(theme: Theme, filter: FileFilter, patch: Patch, isRead: (PatchFile) -> Boolean?) {
    val (title, about) = filter.emptyWords(patch, isRead)
    Column(Modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Text(title, Type.titleM, theme.text.primary)
        Text(about, Type.bodyM, theme.text.secondary)
        if (filter.hideTests) Button(theme, "Show test files", Modifier.fillMaxWidth(), small = true) { filter.hideTests(false) }
        if (filter.hideViewed) Button(theme, "Show viewed files", Modifier.fillMaxWidth(), small = true) { filter.hideViewed(false) }
    }
}

@Composable
private fun Words(theme: Theme, words: String, modifier: Modifier = Modifier) {
    Text(words, Type.bodyM, theme.text.secondary, modifier.padding(16.dp))
}

@Composable
private fun Failed(theme: Theme, words: String, modifier: Modifier = Modifier, again: () -> Unit) {
    Column(modifier.fillMaxWidth().padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text(words, Type.bodyM, theme.text.secondary)
        Button(theme, "Try again", Modifier.fillMaxWidth(), onClick = again)
    }
}

/**
 * A patch, file by file. [head] stands above the first one. [hidden] files have no rows; [empty] shows when that is all of
 * them. [jump] brings a file to the top, also a hidden one. [wrap]: long lines go on under themselves. [contents]: the whole
 * file, for the lines between and after its hunks; null where there is none. [folds]: the files folded by hand, kept.
 */
@Composable
fun PatchView(
    theme: Theme, patch: Patch, modifier: Modifier = Modifier, list: LazyListState = rememberLazyListState(), extras: PatchExtras? = null, head: (@Composable () -> Unit)? = null,
    end: (@Composable () -> Unit)? = null, hidden: Set<Int> = emptySet(), jump: PatchJump? = null, empty: (@Composable () -> Unit)? = null, wrap: Boolean = false,
    contents: FileReader? = null, folds: FileFolds? = null, source: ChangesSource? = null,
) {
    val scope = rememberCoroutineScope()
    val listing = patch.listing ?: patch
    val model = remember(listing, folds) { ChangesModel(patch, scope, folds) }
    // Keep the visible row anchored when files above it gain their lines.
    LaunchedEffect(model, patch, list, head != null) {
        val above = if (head == null) 0 else 1
        model.take(patch, list.firstVisibleItemIndex - above)?.let {
            list.requestScrollToItem(it + above, list.firstVisibleItemScrollOffset)
        }
    }
    if (source != null && patch.listing != null) LaunchedEffect(model, source, list) {
        val above = if (head == null) 0 else 1
        snapshotFlow { list.layoutInfo.visibleItemsInfo.let { v -> if (v.isEmpty()) emptyList<Int>() to 0 else model.missing(v.first().index - above, v.last().index - above, AHEAD, GROUP) } }
            .distinctUntilChanged().collect { (files, now) -> if (now > 0) source.near(files, now) }
    }
    var shown by remember(listing) { mutableStateOf(emptySet<Int>()) }
    LaunchedEffect(model, hidden, shown) { model.hide(hidden - shown) }
    val target = jump?.file
    LaunchedEffect(model, target) {
        if (target == null || target !in patch.files.indices) return@LaunchedEffect
        if (target in hidden) shown = shown + target
        model.hide(hidden - shown)
        list.scrollToItem(model.rows.startOf(target) + if (head == null) 0 else 1)
        jump.file = null
    }
    val density = LocalDensity.current
    val res = LocalResources.current
    val pens = remember(theme, density, res) { Pens(theme, density, res) }
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LaunchedEffect(model, model.longest, wrap) { model.reach = if (wrap) 0f else pens.reach(model.longest, model.width) }
    Box(
        modifier.fillMaxWidth().clipToBounds()
            .onSizeChanged {
                model.width = it.width.toFloat()
                model.reach = if (wrap) 0f else pens.reach(model.longest, model.width)
            }
            .scrollable(model.sideways, Orientation.Horizontal, reverseDirection = true),
    ) {
        val rows = model.rows
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = bottom + 24.dp)) {
            if (head != null) item("head") { head() }
            items(rows.size, { rows.keyOf(it) }, { rows[it].javaClass }) { i ->
                when (val r = rows[i]) {
                    is DiffRow.Head -> Head(theme, model.patch.files[r.file], r.isOpen, extras, model, r.file)
                    is DiffRow.Gap -> if (contents != null && r.skipped > 0) OpenableGap(theme, pens, model, r, contents) else Gap(theme, pens, model.patch.files[r.file].hunks.getOrNull(r.hunk)?.header.orEmpty(), r.skipped)
                    is DiffRow.Context -> ContextLine(pens, model, r, wrap)
                    is DiffRow.Line -> if (extras == null) Line(pens, model, r, wrap) else Spoken(theme, pens, model, r, extras, wrap)
                    is DiffRow.Note -> Words(theme, noteOf(r.what, model.patch.files[r.file]), if (r.what == NoteKind.Unreadable && source != null) Modifier.fillMaxWidth().tap(theme, label = "Load the diff again") { source.again(r.file) } else Modifier)
                }
            }
            if (rows.size == 0 && empty != null) item("hidden") { empty() }
            if (patch.isCut) item("cut") { Words(theme, "The machine sent only the first part: the changes are too large.") }
            if (end != null) item("end") { end() }
        }
        Pinned(theme, model, list, extras, if (head == null) 0 else 1)
    }
}

/** The head of the file whose lines are at the top; the next head pushes it out. */
@Composable
private fun Pinned(theme: Theme, model: ChangesModel, list: LazyListState, extras: PatchExtras?, above: Int) {
    val at by remember(model, list) {
        derivedStateOf {
            val first = list.firstVisibleItemIndex - above
            if (first < 0 || first >= model.rows.size) -1 else model.rows.fileAt(first)
        }
    }
    if (at < 0) return
    val file = at
    Box(
        Modifier.graphicsLayer {
            val next = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index > list.firstVisibleItemIndex && it.index - above < model.rows.size && it.index >= above && model.rows[it.index - above] is DiffRow.Head }
            translationY = if (next == null) 0f else minOf(0f, next.offset - size.height)
        },
    ) { Head(theme, model.patch.files[file], !model.rows.isFolded(file), extras, model, file) }
}

@Composable
private fun Head(theme: Theme, file: PatchFile, isOpen: Boolean, extras: PatchExtras?, model: ChangesModel, index: Int) {
    val edge = theme.stroke.subtle
    Row(
        Modifier.fillMaxWidth().surface(theme.bg.inset)
            .drawBehind {
                val h = hairline()
                drawRect(edge, Offset.Zero, Size(size.width, h))
                drawRect(edge, Offset(0f, size.height - h), Size(size.width, h))
            }
            .tap(theme, label = if (isOpen) "Fold" else "Unfold") { model.toggle(index) }
            .defaultMinSize(minHeight = 48.dp).padding(start = 12.dp, end = 16.dp),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Icon(if (isOpen) Icons.ChevronDown else Icons.ChevronRight, theme.text.tertiary, size = 16.dp)
        Column(Modifier.weight(1f).semantics { heading() }) {
            // The name is what tells files apart: it is never the part that is cut off.
            Text(file.path.substringAfterLast('/'), Type.codeBlock, theme.text.primary, maxLines = 1)
            val where = file.path.substringBeforeLast('/', "")
            if (where.isNotEmpty()) Text(where, Type.labelS, theme.text.tertiary, maxLines = 1)
        }
        val what = changeOf(file)
        if (what != null) Text(what, Type.labelS, theme.text.tertiary)
        Counts(theme, file.added, file.removed)
        val read = extras?.isRead(file)
        if (read != null) IconButton(theme, if (read) Icons.Check else Icons.Eye, if (read) "Viewed, take back" else "Mark as viewed", color = if (read) theme.accent.text else theme.text.tertiary) {
            extras.read(file, !read)
            // What was read is out of the way.
            if (!read && isOpen) model.toggle(index)
        }
    }
}

@Composable
private fun Counts(theme: Theme, added: Int, removed: Int, modifier: Modifier = Modifier) {
    val (plus, minus) = theme.countColors()
    Row(modifier, Arrangement.spacedBy(6.dp)) {
        if (added > 0) Text("+$added", Type.labelM, plus)
        if (removed > 0) Text("−$removed", Type.labelM, minus)
    }
}

@Composable
private fun Gap(theme: Theme, pens: Pens, header: String, skipped: Int) {
    val lines = if (skipped == 0) "" else if (skipped == 1) "1 line not shown" else "$skipped lines not shown"
    val words = listOf(lines, header).filter { it.isNotEmpty() }.joinToString("  ·  ")
    if (words.isEmpty()) return Spacer(Modifier.height(6.dp))
    val start = with(LocalDensity.current) { pens.start.toDp() }
    Text(words, Type.labelS, theme.text.tertiary, Modifier.fillMaxWidth().padding(start = start, top = 8.dp, end = 16.dp, bottom = 8.dp), maxLines = 1)
}

/** A line that can be spoken about, with what was said. */
@Composable
private fun Spoken(theme: Theme, pens: Pens, model: ChangesModel, row: DiffRow.Line, extras: PatchExtras, wrap: Boolean) {
    Column(Modifier.fillMaxWidth()) {
        Box(
            if (!extras.canComment) Modifier else Modifier.combinedClickable(onLongClick = { extras.hold(row.file, row.line) }, onLongClickLabel = "Begin a stretch", onClickLabel = "Comment") { extras.tap(row.file, row.line) }
                .drawWithContent {
                    drawContent()
                    if (extras.isHeld(row.file, row.line)) drawRect(theme.accent.base, alpha = 0.18f)
                },
        ) { Line(pens, model, row, wrap) }
        if (extras.has(row.file, row.line)) extras.Below(theme, row.file, row.line)
    }
}

@Composable
private fun Line(pens: Pens, model: ChangesModel, row: DiffRow.Line, wrap: Boolean) {
    val file = model.patch.files[row.file]
    val kind = file.kind(row.line)
    val text = remember(model, row) { model.line(row.file, row.line) }
    val runs = model.colours(row.file)?.of(row.line)
    val number = if (kind == LineKind.Removed) file.oldNumber(row.line) else file.newNumber(row.line)
    val starts = if (wrap) remember(text, model.width) { pens.rows(text, model.width) } else null
    val height = with(LocalDensity.current) { (pens.line * (starts?.size ?: 1)).toDp() }
    Spacer(
        Modifier.fillMaxWidth().height(height)
            .semantics { contentDescription = spoken(kind, number, text) }
            .drawBehind { with(pens) { if (starts == null) drawLine(text, kind, number, model.x, runs) else drawWrapped(text, kind, number, starts, runs) } },
    )
}

private fun spoken(kind: LineKind, number: Int, text: LineText): String = when (kind) {
    LineKind.Added -> "Added, line $number: "
    LineKind.Removed -> "Removed, line $number: "
    LineKind.Same -> "Line $number: "
} + text.text.trim() + if (text.isCut) ", cut off" else ""

internal fun changeOf(file: PatchFile): String? = when (file.change) {
    FileChange.Added -> "New"
    FileChange.Deleted -> "Deleted"
    FileChange.Renamed -> "Moved"
    FileChange.Copied -> "Copied"
    FileChange.Modified -> null
}

internal fun noteOf(what: NoteKind, file: PatchFile): String = when (what) {
    NoteKind.Binary -> "Binary file"
    NoteKind.Moved -> "From ${file.oldPath}"
    NoteKind.Mode -> "Mode ${file.modes?.old} to ${file.modes?.new}"
    NoteKind.Empty -> "Empty file"
    NoteKind.Unread -> "Loading diff…"
    NoteKind.Unreadable -> "Could not load diff. Tap to try again."
    NoteKind.Cut -> "File preview exceeds the size limit. Counts include all changes."
}
