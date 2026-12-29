package dev.terncode.feature.inbox.bar

import androidx.compose.ui.unit.dp
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.row.Ink
import dev.terncode.feature.inbox.row.Line
import dev.terncode.feature.inbox.row.RowStyle
import dev.terncode.feature.inbox.search.ActionResult
import dev.terncode.feature.inbox.search.CommandResult
import dev.terncode.feature.inbox.search.LinkResult
import dev.terncode.feature.inbox.search.ProjectResult
import dev.terncode.feature.inbox.search.SearchCommand
import dev.terncode.feature.inbox.search.SearchRange
import dev.terncode.feature.inbox.search.SearchResult
import dev.terncode.feature.inbox.search.ThreadResult

/** Text in pieces, some of them found. */
internal class MarkedLine(val parts: List<Part>) {
    class Part(val line: Line, val found: Boolean)
}

/** [text] cut at [ranges], on one line of [room] pixels. */
internal fun markLine(text: String, ranges: List<SearchRange>, plain: Ink, found: Ink, room: Float): MarkedLine {
    val parts = ArrayList<MarkedLine.Part>(ranges.size * 2 + 1)
    var left = room
    for ((piece, hit) in pieces(text, ranges)) {
        if (left <= 0f) break
        val line = (if (hit) found else plain).fit(piece, left)
        parts += MarkedLine.Part(line, hit)
        left -= line.width
        if (line.text != piece) break
    }
    return MarkedLine(parts)
}

/** The text in order, each piece with whether it was found. Ranges outside the text are ignored. */
internal fun pieces(text: String, ranges: List<SearchRange>): List<Pair<String, Boolean>> = buildList {
    var at = 0
    for (r in ranges) {
        if (r.start < at || r.end > text.length || r.start >= r.end) continue
        if (r.start > at) add(text.substring(at, r.start) to false)
        add(text.substring(r.start, r.end) to true)
        at = r.end
    }
    if (at < text.length || at == 0) add(text.substring(at) to false)
}

/** One search result, measured. Theme-independent, like the rows of the list. */
internal class ResultShape(val title: MarkedLine, val detail: MarkedLine?, val end: Line)

internal fun shapeResult(result: SearchResult, style: RowStyle, now: Long): ResultShape {
    val inks = style.inks
    val end = inks.time.let { ink ->
        when (result) {
            is ThreadResult -> style.clockInk(result.row).line(style.label(result.row, now))
            is CommandResult, is ActionResult -> ink.line("Command")
            is ProjectResult -> ink.line("Project")
            is LinkResult -> ink.line(result.link.kind)
        }
    }
    val gap = with(style.density) { 12.dp.toPx() }
    val room = style.width - style.textX - style.gutter - gap - end.width
    val title = markLine(titleOf(result), result.ranges, inks.found, inks.foundMark, room)
    return ResultShape(title, detailOf(result, style, room), end)
}

private fun titleOf(result: SearchResult): String = when (result) {
    is ThreadResult -> result.row.title
    is CommandResult -> result.command.title
    is ActionResult -> result.action.title
    is ProjectResult -> result.project.name
    is LinkResult -> result.link.title
}

private fun detailOf(result: SearchResult, style: RowStyle, room: Float): MarkedLine? {
    if (result !is ThreadResult) return null
    val ink = style.inks.detail
    val hint = result.hint
    return when {
        // Who wrote it, as T3 has it before the words it found.
        result.fromMessages && result.snippet.isNotEmpty() -> led(if (result.byUser) "You: " else "Agent: ", result.snippet, result.snippetRanges, style, room)
        result.fromMessages -> markLine("Found in messages", emptyList(), ink, ink, room)
        hint != null -> led(hint.label + " ", hint.text, hint.ranges, style, room)
        else -> markLine("${result.row.project.name} · ${sectionName(result.row)}", emptyList(), ink, ink, room)
    }
}

private fun led(lead: String, text: String, ranges: List<SearchRange>, style: RowStyle, room: Float) =
    markLine(lead + text, ranges.map { SearchRange(it.start + lead.length, it.end + lead.length) }, style.inks.detail, style.inks.detailMark, room)

internal fun sectionName(row: InboxRow): String = when (row.bucket) {
    Bucket.NeedsYou -> "Needs you"
    Bucket.Working -> "Working"
    Bucket.Recent -> "Recent"
    Bucket.Snoozed -> "Snoozed"
    Bucket.Settled -> "Settled"
}

internal fun SearchCommand.icon(): IconShape = when (this) {
    SearchCommand.Usage -> Icons.Chart
    SearchCommand.Settings -> Icons.Gear
    SearchCommand.Environments -> Icons.Monitor
    SearchCommand.Appearance -> Icons.Sun
    SearchCommand.NewThread -> Icons.Compose
    SearchCommand.Archive -> Icons.Archive
    SearchCommand.Projects -> Icons.Folder
    SearchCommand.AddProject -> Icons.Plus
    SearchCommand.Triage -> Icons.Warning
    SearchCommand.ScheduledTasks -> Icons.Calendar
    SearchCommand.PullRequests -> Icons.PullRequest
    SearchCommand.HiddenModels -> Icons.EyeOff
}

/** What a screen reader says for a result. */
internal fun speakResult(result: SearchResult): String = when (result) {
    is ThreadResult -> "${result.row.title}. ${result.row.project.name}. ${if (result.fromMessages) "Found in messages" else sectionName(result.row)}"
    is CommandResult -> "${result.command.title}. Command"
    is ActionResult -> "${result.action.title}. Command"
    is ProjectResult -> "${result.project.name}. Project"
    is LinkResult -> "${result.link.title}. ${result.link.kind}"
}
