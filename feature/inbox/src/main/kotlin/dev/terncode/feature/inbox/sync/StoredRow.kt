package dev.terncode.feature.inbox.sync

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.CaptainMark
import dev.terncode.feature.inbox.model.GroupIcon
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LineKind
import dev.terncode.feature.inbox.model.ProviderMark
import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RequestKind
import dev.terncode.feature.inbox.model.RowGroup
import dev.terncode.feature.inbox.model.RowLine
import dev.terncode.feature.inbox.model.RowMarks
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowPull
import dev.terncode.feature.inbox.model.RowRequest
import dev.terncode.feature.inbox.model.RowStatus
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.sortKey

/**
 * The short form of a row that the store keeps in `thread_shell.line`, for the first frame after a start. No JSON: it is
 * read for 40 rows while the app starts. The command of a request is left out, so that such a row offers Review and never
 * Allow until the machine has been asked again.
 */
object StoredRow {
    /** The place of rows that are not listed, behind all that are. */
    const val UNLISTED = 9L

    fun encode(row: InboxRow): String {
        val p = row.project
        val pull = row.marks.pull
        val line = if (row.line.kind == LineKind.Code) RowLine(LineKind.Plain, "Wants to run a command") else row.line
        return listOf(
            VERSION, p.id, p.name, p.letter, p.avatar, row.time.activityAt, row.time.workingSince, row.time.snoozedUntil, if (row.place.pinned) 1 else 0,
            line.kind.name, line.text.take(MOST), line.files, line.added, line.removed, row.marks.provider.name, row.marks.branch.orEmpty(),
            pull?.number ?: -1, pull?.state?.name.orEmpty(), pull?.title.orEmpty().take(MOST), row.request?.id.orEmpty(), row.request?.kind?.name.orEmpty(),
            row.status?.kind?.name.orEmpty(), row.status?.since ?: 0, if (row.place.canSnooze) 1 else 0,
            row.marks.group?.id.orEmpty(), row.marks.group?.name.orEmpty().take(MOST), row.marks.group?.icon?.code().orEmpty(),
            row.marks.captain?.let { "${row.place.sortKey},${if (it.hasLine) 1 else 0},${it.working}" }.orEmpty(),
        ).joinToString(SEPARATOR) { it.toString().replace(SEPARATOR, " ") }
    }

    /** [bucket], [sortKey] and the rest are the columns of the row. Null for what this version cannot read. */
    @Suppress("LongParameterList") // the columns
    fun decode(environmentId: String, threadId: String, title: String, bucket: Long, unread: Boolean, line: String, now: Long): InboxRow? {
        val f = line.split(SEPARATOR)
        // A line from before the status has none; one from before the snooze rule can be snoozed.
        if (f.size !in setOf(FIELDS, FIELDS_BEFORE_CAPTAIN, FIELDS_BEFORE_ICON, FIELDS_BEFORE_GROUP, FIELDS_BEFORE_SNOOZE, FIELDS_BEFORE_STATUS) || f[0] != VERSION) return null
        val at = Bucket.entries.getOrNull(bucket.toInt()) ?: return null
        return runCatching {
            val until = f[7].toLong()
            // Its time has come while the app was away.
            val expired = at == Bucket.Snoozed && until <= now
            val place = if (expired) Bucket.Recent else at
            val time = RowTime(f[5].toLong(), f[6].toLong(), if (expired) 0 else until)
            val project = RowProject(environmentId, f[1], f[2], f[3], f[4].toInt())
            // A captain keeps its place whatever its turns do: when it was last written to does not say where it stands.
            val captain = f.getOrNull(27)?.takeIf { it.isNotEmpty() }?.split(',')?.map(String::toLong)
            val marks = RowMarks(ProviderMark.valueOf(f[14]), pull(f), f[15].ifEmpty { null }, group = group(f), captain = captain?.let { CaptainMark(it[1] == 1L, it[2].toInt()) })
            val request = if (f[19].isEmpty()) null else RowRequest(f[19], RequestKind.valueOf(f[20]))
            InboxRow(
                ThreadKey(environmentId, threadId), project, title, RowPlace(place, captain?.get(0)?.takeIf { place == Bucket.Recent } ?: sortKey(place, time), f[8] == "1", unread, f.getOrNull(23) != "0"), time,
                RowLine(LineKind.valueOf(f[9]), f[10], f[11].toInt(), f[12].toInt(), f[13].toInt()), marks, request, status(f),
            )
        }.getOrNull()
    }

    private fun pull(f: List<String>): RowPull? = f[16].toInt().let { if (it < 0) null else RowPull(it, PullState.valueOf(f[17]), f[18]) }

    private fun group(f: List<String>): RowGroup? {
        val id = f.getOrNull(24)?.takeIf { it.isNotEmpty() } ?: return null
        return RowGroup(id, f.getOrNull(25)?.takeIf { it.isNotEmpty() } ?: return null, GroupIcon.decode(f.getOrNull(26)))
    }

    private fun status(f: List<String>): RowStatus? =
        f.getOrNull(21)?.takeIf { it.isNotEmpty() }?.let { RowStatus(RowStatusKind.valueOf(it), f[22].toLong()) }

    private const val VERSION = "1"
    private const val SEPARATOR = "\u001f"
    private const val FIELDS = 28
    private const val FIELDS_BEFORE_CAPTAIN = 27
    private const val FIELDS_BEFORE_ICON = 26
    private const val FIELDS_BEFORE_GROUP = 24
    private const val FIELDS_BEFORE_SNOOZE = 23
    private const val FIELDS_BEFORE_STATUS = 21
    private const val MOST = 200
}
