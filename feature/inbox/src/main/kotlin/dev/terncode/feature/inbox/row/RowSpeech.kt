package dev.terncode.feature.inbox.row

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowLine

/** What a screen reader says for a row, most important first. [machine] is null when there is only one. */
internal fun speak(row: InboxRow, machine: String?, now: Long): String = buildList {
    add(row.title)
    if (row.unreadShown) add("unread")
    if (row.place.pinned) add("pinned")
    if (row.marks.captain != null) add("captain")
    add(spokenLine(row))
    add(spokenTime(row, now))
    // The line may have said it.
    val project = if (row.line.kind == LineKind.Plain && row.project.name in row.line.text) "" else row.project.name
    add(listOf(project, machine?.let { "on $it" }.orEmpty()).filter { it.isNotEmpty() }.joinToString(" "))
    row.marks.pull?.let { add("pull request ${it.number}, ${pullWord(it.state)}") }
    row.marks.issue?.let { add("issue $it") }
    row.marks.captain?.working?.takeIf { it > 0 }?.let { add(if (it == 1) "1 thread working" else "$it threads working") }
    if (row.marks.subagents > 0) add(if (row.marks.subagents == 1) "1 subagent working" else "${row.marks.subagents} subagents working")
    if (row.marks.queued) add("messages queued to send")
}.filter { it.isNotEmpty() }.joinToString(". ")

private fun spokenLine(row: InboxRow): String {
    val words = lineWords(row.line)
    return if (row.request?.kind == RequestKind.Command) "Asks to run: $words" else words
}

private fun lineWords(line: RowLine): String = when (line.kind) {
    LineKind.Question -> "Asks: ${line.text}"
    LineKind.Edits -> "Wants to edit ${if (line.files == 1) "1 file" else "${line.files} files"}, ${line.added} added, ${line.removed} removed"
    LineKind.Plain, LineKind.Code, LineKind.Failed -> line.text
}

private fun spokenTime(row: InboxRow, now: Long): String = when {
    row.bucket == Bucket.Snoozed -> "Snoozed"
    row.shown != null -> row.shown!!.let { if (it.since > 0) "${it.kind.words} for ${spell(now - it.since)}" else it.kind.words }
    row.working -> "Working for ${spell(now - row.time.workingSince)}"
    now - row.time.activityAt < MINUTE -> "now"
    else -> "${spell(now - row.time.activityAt)} ago"
}

private fun spell(ms: Long): String {
    val m = maxOf(0L, ms / MINUTE)
    return when {
        m < 1 -> "less than a minute"
        m < 60 -> count(m, "minute")
        m < 1440 -> count(m / 60, "hour")
        m < 43_200 -> count(m / 1440, "day")
        else -> count(m / 43_200, "month")
    }
}

private fun count(n: Long, unit: String) = if (n == 1L) "1 $unit" else "$n ${unit}s"

private fun pullWord(state: PullState) = when (state) {
    PullState.Open -> "open"
    PullState.Draft -> "draft"
    PullState.Merged -> "merged"
    PullState.Closed -> "closed"
    PullState.Unknown -> "linked"
}

private const val MINUTE = 60_000L
