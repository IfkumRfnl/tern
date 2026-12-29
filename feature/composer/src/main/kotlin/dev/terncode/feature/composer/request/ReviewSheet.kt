package dev.terncode.feature.composer.request

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import dev.terncode.design.components.Button
import dev.terncode.design.components.ButtonKind
import dev.terncode.design.components.IconButton
import dev.terncode.design.components.Text
import dev.terncode.design.components.surface
import dev.terncode.design.icons.Icons
import dev.terncode.design.overlay.SheetHeader
import dev.terncode.design.overlay.sheetBottom
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.composer.model.ApprovalKind
import dev.terncode.feature.composer.model.ApprovalRequest
import dev.terncode.feature.composer.model.Decision
import dev.terncode.feature.composer.model.approvalTitle
import dev.terncode.feature.composer.model.hasNoWords
import dev.terncode.feature.composer.model.offersAllow
import dev.terncode.feature.composer.model.offersDeny
import kotlinx.coroutines.flow.first

/**
 * The whole of what is asked, with a name for every character that does not show. Allow counts only once the end has
 * been on screen. More than [ReviewLimit] is never whole, so it cannot be allowed from here at all.
 */
@Composable
internal fun ReviewSheet(theme: Theme, control: RequestControl, r: ApprovalRequest, onClose: () -> Unit) {
    val lines = remember(r) { reviewLines(r.text) }
    val scroll = rememberLazyListState()
    val seen = rememberSeen(scroll)
    val notice = control.notice(control.shown ?: r)
    val guard = rememberGuard(r.asked, notice ?: "")
    val ways = reviewWays(r)
    CloseWhenOver(control, r, onClose)
    Column(Modifier.guarded(guard)) {
        SheetHeader(theme, approvalTitle(r)) {
            IconButton(theme, Icons.Copy, "Copy") { control.composer.host.copy(r.text) }
        }
        if (r.why.isNotEmpty()) Text(r.why, Type.labelM, theme.text.secondary, Modifier.padding(horizontal = 16.dp))
        if (!hasNoWords(r)) Lines(theme, lines, scroll, Modifier.weight(1f, fill = false))
        ways.instead?.let { Text("$it ${control.reach.name}.", Type.labelM, theme.status.warning, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        allowWarning(r)?.let { Text(it, Type.labelM, theme.status.warning, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        r.offer.override?.let { WhyAsked(theme, it) }
        notice?.let { Text(it, Type.labelM, theme.text.secondary, Modifier.padding(start = 16.dp, top = 8.dp, end = 16.dp)) }
        Row(
            Modifier.sheetBottom(12.dp).padding(start = 16.dp, top = 12.dp, end = 16.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            if (ways.changes) Button(theme, "See changes", Modifier.weight(1f)) { control.composer.host.openChanges(r) }
            if (notice != null) return@Row
            if (offersDeny(r)) {
                Button(theme, "Deny", Modifier.weight(1f), guarded = !guard.open) { guard.tap { control.decide(r, Decision.Decline) } }
            }
            if (ways.allow) {
                Button(theme, "Allow", Modifier.weight(1f), ButtonKind.Primary, enabled = seen, guarded = !guard.open) {
                    guard.tap { control.decide(r, Decision.Accept) }
                }
            }
        }
    }
}

/** Answered elsewhere, another request, or other words: there is nothing to answer here any more. */
@Composable
internal fun CloseWhenOver(control: RequestControl, r: ApprovalRequest, onClose: () -> Unit) {
    LaunchedEffect(r.asked) {
        snapshotFlow { control.isCurrent(r) }.first { !it }
        onClose()
    }
}

@Composable
private fun Lines(theme: Theme, lines: List<String>, scroll: LazyListState, modifier: Modifier) {
    val style = remember(theme) { Type.codeBlock.copy(color = theme.text.primary, textDirection = TextDirection.Ltr) }
    Box(
        modifier
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .fillMaxWidth()
            .surface(theme.bg.inset, theme.stroke.subtle, Radius.input)
            .padding(horizontal = 13.dp, vertical = 11.dp),
    ) {
        LazyColumn(state = scroll) {
            items(lines) { line ->
                BasicText(remember(theme, line) { buildAnnotatedString { appendParts(theme, line) } }, Modifier.fillMaxWidth(), style)
            }
        }
    }
}

/** Whether the end of the list has been on screen. Stays true. */
@Composable
private fun rememberSeen(scroll: LazyListState): Boolean {
    var seen by remember(scroll) { mutableStateOf(false) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.layoutInfo.totalItemsCount > 0 && !scroll.canScrollForward }.first { it }
        seen = true
    }
    return seen
}

/** [allow]: whether the sheet can offer it at all. [instead]: why not, and where it can be answered. [changes]: they can be looked at. */
internal class ReviewWays(val allow: Boolean, val instead: String?, val changes: Boolean)

/** A request without words, or with more than is shown, is never allowed from here. */
internal fun reviewWays(r: ApprovalRequest): ReviewWays {
    val changes = r.kind == ApprovalKind.FileChange
    return when {
        hasNoWords(r) -> ReviewWays(false, if (changes) "It came without words. Look at the changes, or answer it on" else "It came without words. Answer it on", changes)
        r.text.length > ReviewLimit -> ReviewWays(false, "Too long to show here. Answer it on", false)
        else -> ReviewWays(offersAllow(r), null, false)
    }
}

/** T3 shows this much at most (APPROVAL_TEXT_LIMIT). */
internal const val ReviewLimit = 100_000
private const val PIECE = 400

/** Lines, and pieces of very long ones, so that nothing of any length is laid out at once. */
internal fun reviewLines(text: String): List<String> = text.take(ReviewLimit).split('\n').flatMap { line ->
    if (line.length <= PIECE) listOf(line) else pieces(line)
}

/** Never inside a code point. */
private fun pieces(line: String): List<String> {
    val out = ArrayList<String>()
    var from = 0
    while (from < line.length) {
        var to = minOf(from + PIECE, line.length)
        if (to < line.length && Character.isLowSurrogate(line[to]) && Character.isHighSurrogate(line[to - 1])) to--
        out += line.substring(from, to)
        from = to
    }
    return out
}
