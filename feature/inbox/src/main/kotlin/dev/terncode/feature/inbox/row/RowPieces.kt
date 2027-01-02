// The lines of a thread row after T3 Code apps/mobile/src/features/threads/thread-list-items.tsx (ThreadRowLines,
// threadRowItemNode, the slim row) at bd8b92385. MIT, see NOTICE.
package dev.terncode.feature.inbox.row

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.COMMAND_MARK
import dev.terncode.feature.inbox.model.GroupDiff
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.MachineKind
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowItem
import dev.terncode.feature.inbox.model.RowLayout
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowLineAt
import dev.terncode.feature.inbox.model.RowToken
import dev.terncode.feature.inbox.model.commandFits
import dev.terncode.feature.inbox.model.RowStatusKind
import kotlin.math.max

/** A row's machine as the row shows it. */
internal data class MachineMark(val name: String, val kind: MachineKind)

/** Something drawn in a row: [line] after its picture, if it has one, in the box at [x], [y] of [height]. */
internal class Piece(val kind: Kind, val x: Float, val y: Float, val width: Float, val height: Float, val line: Line? = null, val more: Line? = null, val asked: AskedLine? = null) {
    enum class Kind { ProjectIcon, Captain, Title, ProjectName, Machine, Branch, Pull, Issues, Agents, Subagents, End, Pin, Queued, Asked }
}

/** The finished texts of one row, and its height. Independent of the theme. */
internal class RowShape(
    val row: InboxRow,
    val label: String,
    /** The machine it was shaped with; null with one machine. */
    val machine: MachineMark?,
    /** What differs in its group; null for a row in none. */
    val diff: GroupDiff?,
    val slim: Boolean,
    val pieces: List<Piece>,
    val height: Int,
    /** Where a check circle stands, centred on the title's first line. */
    val titleMiddle: Float,
    /** The row shows the whole command that its request asks about. Measured, not guessed. */
    val showsCommand: Boolean = false,
)

/** What a request asks or a failed run says, in place of a line's words. [mark] is the `$` before a command; [added] and [removed] follow. */
internal class AskedLine(val words: Line, val failed: Boolean = false, val mark: Line? = null, val added: Line? = null, val removed: Line? = null)

/** The row while the label at its end reads [label]. [machine]: its machine, with more than one; [diff]: for a row in a group. */
internal fun RowStyle.shape(row: InboxRow, label: String, now: Long, machine: MachineMark?, diff: GroupDiff? = null): RowShape =
    if (isSlim(row) && diff == null) slim(row, label, machine) else CardShaper(this, row, label, machine, diff).shape()

private fun RowStyle.slim(row: InboxRow, label: String, machine: MachineMark?): RowShape {
    val h = max(slimMin, slimPadY * 2 + inks.titleSlim.height)
    val lineH = inks.titleSlim.height
    val y = (h - lineH) / 2
    val end = inks.slimTime.line(label)
    val icon = !layout.hides(RowItem.ProjectIcon)
    val x = if (icon) textLeft(true) else left(true)
    val pieces = ArrayList<Piece>(4)
    if (icon) pieces += Piece(Piece.Kind.ProjectIcon, left(true), y + (lineH - this.icon) / 2, this.icon, this.icon)
    val alarm = if (row.bucket == Bucket.Snoozed && row.time.snoozedUntil > 0) statusIcon + statusGap else 0f
    var right = width - gutter - end.width - alarm
    pieces += Piece(Piece.Kind.End, right, y, end.width + alarm, lineH, end)
    row.marks.issue?.takeIf { !layout.hides(RowItem.Issues) }?.let {
        val line = inks.pull.line(it.removePrefix("#"))
        val w = pullIcon + pullGap + line.width
        right -= markGap + w
        pieces += Piece(Piece.Kind.Issues, right, y, w, lineH, line)
    }
    pieces += Piece(Piece.Kind.Title, x, y, right - markGap - x, lineH, inks.titleSlim.fit(flat(row.title), right - markGap - x))
    return RowShape(row, label, machine, null, true, pieces, h.toInt(), h / 2)
}

private class CardShaper(private val s: RowStyle, private val row: InboxRow, private val label: String, private val machine: MachineMark?, private val diff: GroupDiff?) {
    private val layout = if (diff == null) s.layout else RowLayout.grouped(diff, s.layout)
    private val pieces = ArrayList<Piece>(10)

    /** Tern's: what a request asks, and where a captain's work stands, where T3 has a failed run's error, on the line under the title. */
    private val asks = row.request != null || row.line.kind == LineKind.Failed || row.marks.captain?.hasLine == true
    private val askedLine = if (asks) (if (layout.title == RowLineAt.Bottom) RowLineAt.Middle else RowLineAt.Bottom) else null
    private val lines = layout.resolve(askedLine, ::has)
    private val hasIcon = layout[layout.title].takeWhile { it.item != RowItem.Title }.any { it.item == RowItem.ProjectIcon }
    private val timeAtEnd = layout[RowLineAt.Top].lastOrNull()?.item == RowItem.Time
    private val timeShown = SHOWN.any { line -> layout[line].any { it.item == RowItem.Time } }
    private var showsCommand = false

    /** What the row says at its end: a status wherever its time would be; without a time, the status alone, so it is never lost. */
    private val saysEnd = timeShown || s.statusOf(row) != null && !s.isSlim(row) || row.bucket == Bucket.Snoozed && diff?.wake == true

    fun shape(): RowShape {
        var y = s.padY
        var first = true
        var titleMiddle = 0f
        for (at in SHOWN) {
            val tokens = lines[at] ?: continue
            if (!first) y += s.lineGap
            first = false
            val isTitle = at == layout.title
            if (isTitle) titleMiddle = y + s.inks.title.height / 2
            y += line(at, tokens, y, isTitle, below = at > layout.title)
        }
        var h = y + s.padY
        if (diff != null && h < s.groupMin) {
            // T3 `min-h-[48px] justify-center`.
            val shift = (s.groupMin - h) / 2
            h = s.groupMin
            titleMiddle += shift
            return done(h, titleMiddle, pieces.map { Piece(it.kind, it.x, it.y + shift, it.width, it.height, it.line, it.more, it.asked) })
        }
        return done(h, titleMiddle, pieces)
    }

    private fun done(h: Float, titleMiddle: Float, all: List<Piece>) = RowShape(row, label, machine, diff, false, all, h.toInt(), titleMiddle, showsCommand)

    /** Lays one line out and gives its height. */
    private fun line(at: RowLineAt, all: List<RowToken>, y: Float, isTitle: Boolean, below: Boolean): Float {
        val lineH = if (isTitle) s.inks.title.height else s.inks.meta.height
        val left = s.left(false) + if (below && hasIcon) s.icon + s.iconGap else 0f
        var right = s.width - s.gutter
        if (at == RowLineAt.Top) right = trailing(y, lineH, right)
        val tokens = (if (at == RowLineAt.Top && timeAtEnd) all.filter { it.item != RowItem.Time } else all).filter { it.item == RowItem.Spacer || has(it) }
        if (at == askedLine) {
            asked(tokens.filter { !isText(it) && it.item != RowItem.Spacer }, left, right, y, lineH)
            return lineH
        }
        if (tokens.isEmpty()) return kept(isTitle, lineH, 1)
        val spacers = tokens.count { it.item == RowItem.Spacer }
        val gaps = s.markGap * (tokens.size - 1)
        val natural = tokens.map(::natural)
        val fixed = tokens.indices.sumOf { if (isFlexible(tokens[it])) 0.0 else natural[it].toDouble() }.toFloat()
        var room = (right - left - gaps - fixed).coerceAtLeast(0f)
        val widths = natural.toFloatArray()
        val titleAt = tokens.indexOfFirst { it.item == RowItem.Title }
        // Without a spacer the title takes what the others leave; with one it is as wide as its words.
        val grows = titleAt >= 0 && spacers == 0
        val soft = tokens.indices.filter { isFlexible(tokens[it]) && !(grows && it == titleAt) }
        val most = if (grows) (room - MIN_TITLE * s.density.density).coerceAtLeast(0f) else room
        val sum = soft.sumOf { natural[it].toDouble() }.toFloat()
        if (sum > most) for (i in soft) widths[i] = natural[i] * most / sum
        room -= soft.sumOf { widths[it].toDouble() }.toFloat()
        if (grows) widths[titleAt] = room
        val spare = if (spacers > 0) room / spacers else 0f
        var x = left
        var titleLines = 1
        tokens.forEachIndexed { i, t ->
            if (t.item == RowItem.Spacer) x += spare
            else {
                titleLines = max(titleLines, place(t, x, y, widths[i], lineH))
                x += widths[i]
            }
            x += s.markGap
        }
        return kept(isTitle, lineH, titleLines)
    }

    /** Rows of one height keep the room of a title's second line. */
    private fun kept(isTitle: Boolean, lineH: Float, lines: Int): Float {
        val wraps = isTitle && s.titleLines > 1 && layout.sameHeight && layout[layout.title].any { it.item == RowItem.Title && it.form == WRAP }
        return if (wraps) lineH * 2 else lineH * lines
    }

    /** Draws a token's piece; gives how many lines it takes. */
    private fun place(t: RowToken, x: Float, y: Float, w: Float, lineH: Float): Int {
        fun add(kind: Piece.Kind, line: Line? = null) = pieces.add(Piece(kind, x, y, w, lineH, line))
        val marks = row.marks
        when (t.item) {
            RowItem.Title -> {
                val ink = titleInk
                val (a, b) = ink.fit2(flat(row.title), w, if (t.form == WRAP) s.titleLines else 1)
                pieces += Piece(Piece.Kind.Title, x, y, w, lineH, a, b)
                return if (b == null) 1 else 2
            }
            RowItem.ProjectIcon -> pieces += Piece(Piece.Kind.ProjectIcon, x, y + (lineH - s.icon) / 2, s.icon, s.icon)
            RowItem.ProjectName -> add(Piece.Kind.ProjectName, s.inks.meta.fit(row.project.name, w))
            RowItem.Environment -> add(Piece.Kind.Machine, if (t.form == COMPACT) null else s.inks.meta.fit(machine!!.name, w - s.machineIcon - s.statusGap))
            RowItem.Branch -> add(Piece.Kind.Branch, if (t.form == COMPACT) null else s.inks.meta.fit(marks.branch!!, w - s.machineIcon - s.statusGap))
            RowItem.PullRequest -> add(Piece.Kind.Pull, s.inks.pull.line(marks.pull!!.number.toString()))
            RowItem.Issues -> add(Piece.Kind.Issues, s.inks.pull.line(marks.issue!!.removePrefix("#")))
            RowItem.Agents -> add(Piece.Kind.Agents, marks.badge?.let { s.inks.tab.line(it.initials) })
            RowItem.Subagents -> add(Piece.Kind.Subagents, s.inks.pull.line(marks.subagents.toString()))
            RowItem.Time -> pieces += Piece(Piece.Kind.End, x, y, w, lineH, s.endInk(row).line(label))
            RowItem.Terminals, RowItem.Spacer -> Unit
        }
        return 1
    }

    /** T3's trailing slot of the top line, right to left: status or time, the pin, a message waiting to go. Gives where the rest ends. */
    private fun trailing(y: Float, lineH: Float, end: Float): Float {
        var x = end
        val slot = timeAtEnd || !timeShown && saysEnd
        if (slot) {
            val w = endWidth(label)
            pieces += Piece(Piece.Kind.End, end - w, y, w, lineH, s.endInk(row).line(label))
            x -= w
        }
        for ((on, kind, w) in listOf(Triple(row.place.pinned, Piece.Kind.Pin, s.pin), Triple(row.marks.queued, Piece.Kind.Queued, s.queued))) if (on) {
            if (x < end) x -= s.trailGap
            x -= w
            pieces += Piece(kind, x, y, w, lineH)
        }
        if (x == end) return end
        // The title wraps against the widest label its status can get, so a timer that ticks never wraps it anew.
        return if (slot) x - s.markGap - (widest() - endWidth(label)).coerceAtLeast(0f) else x - s.markGap
    }

    private fun endWidth(label: String) = s.endInk(row).width(label) + signWidth()

    private fun signWidth() = if (s.flies(row)) s.ternGap + s.tern else if (hasStatusIcon()) s.statusIcon + s.statusGap else 0f

    private fun hasStatusIcon() = if (s.isSlim(row)) row.bucket == Bucket.Snoozed else s.statusOf(row) != null

    private fun widest(): Float {
        val status = s.statusOf(row).takeIf { !s.isSlim(row) } ?: return s.widestAgo + signWidth()
        val words = if (status.since <= 0) status.kind.words else if (s.flies(row) && status.kind == RowStatusKind.Working) "59m" else "${status.kind.words} 23h 59m"
        return signWidth() + s.endInk(row).width(words)
    }

    private val titleInk get() = if (row.recedes) s.inks.titleSlim else s.inks.title

    private fun natural(t: RowToken): Float = when (t.item) {
        RowItem.Title -> titleInk.width(flat(row.title))
        RowItem.ProjectIcon -> s.icon
        RowItem.ProjectName -> s.inks.meta.width(row.project.name)
        RowItem.Environment -> s.machineIcon + if (t.form == COMPACT) 0f else s.statusGap + s.inks.meta.width(machine!!.name)
        RowItem.Branch -> s.machineIcon + if (t.form == COMPACT) 0f else s.statusGap + s.inks.meta.width(row.marks.branch!!)
        RowItem.PullRequest -> s.pullIcon + s.pullGap + s.inks.pull.width(row.marks.pull!!.number.toString())
        RowItem.Issues -> s.pullIcon + s.pullGap + s.inks.pull.width(row.marks.issue!!.removePrefix("#"))
        RowItem.Subagents -> s.pullIcon + s.pullGap + s.inks.pull.width(row.marks.subagents.toString())
        RowItem.Agents -> s.mark + (row.marks.badge?.let { s.inks.tab.width(it.initials) + s.tabPad * 2 - s.tabOver } ?: 0f)
        // The tern stays where it is while the time beside it grows.
        RowItem.Time -> if (s.flies(row)) widest() else endWidth(label)
        RowItem.Terminals, RowItem.Spacer -> 0f
    } + 0.5f

    private fun isText(t: RowToken) = t.item == RowItem.Title || t.item == RowItem.ProjectName || (t.item == RowItem.Branch || t.item == RowItem.Environment) && t.form != COMPACT

    private fun isFlexible(t: RowToken) = isText(t)

    private fun has(t: RowToken): Boolean = when (t.item) {
        RowItem.Environment -> machine != null
        RowItem.ProjectName -> row.project.name.isNotEmpty()
        RowItem.Branch -> !row.marks.branch.isNullOrEmpty()
        RowItem.PullRequest -> row.marks.pull != null
        RowItem.Issues -> row.marks.issue != null
        RowItem.Subagents -> row.marks.subagents > 0
        RowItem.Terminals -> false
        RowItem.Spacer -> true
        RowItem.Title, RowItem.ProjectIcon, RowItem.Agents, RowItem.Time -> true
    }

    // What a request asks

    private fun asked(badges: List<RowToken>, left: Float, right: Float, y: Float, lineH: Float) {
        var end = right
        for (t in badges.reversed()) {
            val w = natural(t)
            place(t, end - w, y, w, lineH)
            end -= w + s.markGap
        }
        // How many threads of a captain work, beside its own words.
        row.marks.captain?.working?.takeIf { it > 0 }?.let { working ->
            val number = s.inks.pull.line(working.toString())
            val w = s.pullIcon + s.pullGap + number.width
            pieces += Piece(Piece.Kind.Captain, end - w, y, w, lineH, number)
            end -= w + s.markGap
        }
        val room = (end - left).coerceAtLeast(0f)
        pieces += Piece(Piece.Kind.Asked, left, y, room, lineH, asked = words(row.line, room))
        val r = row.request ?: return
        showsCommand = r.kind == RequestKind.Command && r.command != null && row.line.text == r.command && row.line.kind == LineKind.Code && commandFits(r.command, room) { s.inks.code.width(it) }
    }

    private fun words(line: RowLine, room: Float): AskedLine = when (line.kind) {
        LineKind.Plain -> AskedLine(s.inks.meta.fit(flat(line.text), room))
        LineKind.Failed -> AskedLine(s.inks.meta.fit(flat(line.text), room), failed = true)
        LineKind.Question -> AskedLine(s.inks.meta.fit(flat("Asks: ${line.text}"), room))
        LineKind.Code -> {
            val mark = s.inks.code.line(COMMAND_MARK)
            AskedLine(s.inks.code.fit(flat(line.text), room - mark.width), mark = mark)
        }
        LineKind.Edits -> {
            val added = s.inks.diff.line("+${line.added}")
            val removed = s.inks.diff.line("−${line.removed}")
            val files = if (line.files == 1) "1 file" else "${line.files} files"
            AskedLine(s.inks.meta.fit("Wants to edit $files ", room - added.width - s.diffGap - removed.width), added = added, removed = removed)
        }
    }

    private companion object {
        val SHOWN = listOf(RowLineAt.Top, RowLineAt.Middle, RowLineAt.Bottom)
        const val WRAP = "wrap"
        const val COMPACT = "compact"

        /** T3 `min-w-12`. */
        const val MIN_TITLE = 48f
    }
}

/** A title may hold line breaks; on a row they are spaces. */
private fun flat(s: String): String = if (s.any { it < ' ' }) s.map { if (it < ' ') ' ' else it }.joinToString("") else s
