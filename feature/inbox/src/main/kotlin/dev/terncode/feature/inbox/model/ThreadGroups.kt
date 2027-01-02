// Thread groups are ported from T3 Code packages/client-runtime/src/state/threadGroups.ts (threadGroups, threadGroupIcons,
// adjacentGroupMembers, placePinnedGroups, groupDifferences, threadGroupRows, threadGroupCollapsed, listedThreadGroups) and
// threadListLayout.ts (where groups stand, their dot) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable

/** T3's `ThreadGroup`: a group is joined across machines by its id; a name alone could collide. */
@Immutable
data class RowGroup(val id: String, val name: String, val icon: GroupIcon? = null)

/** What differs between a group's threads: its rows show only that. */
@Immutable
data class GroupDiff(val environment: Boolean = false, val model: Boolean = false, val pull: Boolean = false, val project: Boolean = false, /** They wake at different times. */ val wake: Boolean = false) {
    /** Two or more take a line of their own under the title. */
    val twoLines: Boolean get() = (if (environment) 1 else 0) + (if (model) 1 else 0) + (if (pull) 1 else 0) > 1

    companion object {
        val NONE = GroupDiff()
    }
}

/**
 * A grouped row's part of its group's outline. [heading] on the first row only (`Name  ·  3`); the tree line ends at
 * [last]. In the list the heading stands in a row of its own and [first] marks the row under it. [icon] is the group's.
 */
@Immutable
data class GroupOutline(val heading: String?, val last: Boolean, val first: Boolean = false, val icon: GroupIcon? = null, val diff: GroupDiff = GroupDiff.NONE)

/** What a folded group has to say, the most pressing first (T3 `FolderDot`). */
enum class GroupDot { Attention, Failed, Working, Unread }

/**
 * A group's heading in one section, a row of its own: its name and [count], and the group's threads there, which its swipe
 * and its menu act on together (T3 "Settle group", "Snooze group", "Pin group"). [folded]: its threads are not listed.
 */
@Immutable
data class GroupHead(
    val bucket: Bucket, val group: RowGroup, val heading: String, val members: List<InboxRow>,
    val folded: Boolean = false, val count: String = members.size.toString(), val dot: GroupDot? = null,
    /** When all of them wake together; else 0. */
    val wakesAt: Long = 0, val pulls: Int = 0,
) {
    /** Where its swipe waits to slide off; never a thread's key. */
    val key: String get() = "group-$bucket-${group.id}"

    /** What needs the user stands open always. */
    val foldable: Boolean get() = bucket != Bucket.NeedsYou
}

/**
 * T3's Thread groups in the home list, as T3's mobile app has it: in each section the members of a group stand together
 * under the group's heading. Groups lead the active and the snoozed threads; among the pinned and the settled each stands
 * where its highest member would. A pinned member keeps its whole group among the pinned rows, and a grouped thread at
 * work stays with its group. Snoozed and settled stay decisions of each thread.
 * Only rows of machines whose beta is on ([InboxState.groupsOn]) count as grouped. Pure; any thread.
 */
object ThreadGroups {
    /**
     * The list's sections grouped. The source groups them on its own thread; on the main thread this only groups again
     * a section that the filter or the folded Working section made anew. [state] itself when there is nothing to do.
     */
    fun apply(state: InboxState): InboxState {
        if (state.groupsOn.isEmpty()) return state
        val sections = sections(state.sections, state.groupsOn)
        return if (sections === state.sections) state else state.with(sections = sections)
    }

    /** [sections] grouped; the same list when none changes. A section that has its outlines is grouped already. */
    fun sections(sections: List<InboxSection>, on: Set<String>): List<InboxSection> {
        if (on.isEmpty()) return sections
        val groupOf = { r: InboxRow -> r.marks.group?.takeIf { r.key.environmentId in on } }
        if (sections.all { s -> s.outlines != null || s.rows.none { groupOf(it) != null } }) return sections
        val icons = icons(sections, groupOf)
        return keepWorking(sections, groupOf).map { section(it, icons, groupOf) }
    }

    private fun section(s: InboxSection, icons: Map<String, GroupIcon>, groupOf: (InboxRow) -> RowGroup?): InboxSection {
        if (s.outlines != null || s.rows.none { groupOf(it) != null }) return s
        val rows = when (s.bucket) {
            Bucket.Recent -> pinnedFirst(s.rows, groupOf)
            Bucket.Snoozed -> adjacent(s.rows, groupOf, groupsFirst = true)
            else -> adjacent(s.rows, groupOf)
        }
        return InboxSection(s.bucket, rows, s.total, outlines(rows, icons, groupOf))
    }

    /** T3 lists no group in its Working section: a grouped thread at work stays in the active list. */
    private fun keepWorking(sections: List<InboxSection>, groupOf: (InboxRow) -> RowGroup?): List<InboxSection> {
        val working = sections.firstOrNull { it.bucket == Bucket.Working && it.outlines == null } ?: return sections
        val grouped = working.rows.filter { groupOf(it) != null }
        if (grouped.isEmpty()) return sections
        val recent = sections.firstOrNull { it.bucket == Bucket.Recent }
        val joined = InboxSection(Bucket.Recent, (recent?.rows.orEmpty() + grouped).sortedWith(FoldedOrder), (recent?.total ?: 0) + grouped.size)
        val out = sections.mapNotNullTo(ArrayList()) { s ->
            when {
                s === recent -> joined
                s !== working -> s
                working.rows.size == grouped.size -> null
                else -> InboxSection(Bucket.Working, working.rows.filter { groupOf(it) == null }, working.total - grouped.size)
            }
        }
        if (recent == null) out.add(if (out.firstOrNull()?.bucket == Bucket.NeedsYou) 1 else 0, joined)
        return out
    }

    /** A member that joined from an older client may lack the icon: the first one that has it speaks for all. */
    private fun icons(sections: List<InboxSection>, groupOf: (InboxRow) -> RowGroup?): Map<String, GroupIcon> {
        val out = HashMap<String, GroupIcon>()
        for (s in sections) for (r in s.rows) groupOf(r)?.let { g -> g.icon?.let { out.putIfAbsent(g.id, it) } }
        return out
    }

    /** Recent leads with its pinned rows (T3's Pinned shelf); the rest is T3's active list. `placePinnedGroups`. */
    private fun pinnedFirst(rows: List<InboxRow>, groupOf: (InboxRow) -> RowGroup?): List<InboxRow> {
        val pinned = ArrayList<InboxRow>()
        val active = ArrayList<InboxRow>()
        for (r in rows) (if (r.place.pinned) pinned else active) += r
        val pinnedGroups = pinned.mapNotNullTo(HashSet()) { groupOf(it)?.id }
        if (pinnedGroups.isNotEmpty()) {
            val stay = ArrayList<InboxRow>(active.size)
            for (r in active) (if (groupOf(r)?.id in pinnedGroups) pinned else stay) += r
            active.clear()
            active += stay
        }
        return adjacent(pinned, groupOf) + captainsFirst(adjacent(active, groupOf, groupsFirst = true), groupOf)
    }

    /** A captain in a group brings the group along, so its members stay under their heading (T3 `captainsFirst`). */
    private fun captainsFirst(rows: List<InboxRow>, groupOf: (InboxRow) -> RowGroup?): List<InboxRow> {
        val captains = rows.filter { it.marks.captain != null }
        if (captains.isEmpty()) return rows
        val groups = captains.mapNotNullTo(HashSet()) { groupOf(it)?.id }
        val (leads, rest) = rows.partition { it.marks.captain != null || groupOf(it)?.id in groups }
        return leads + rest
    }

    /** `adjacentGroupMembers`: each group's block takes its highest member's place, or all stand first; members keep their order. */
    internal fun adjacent(rows: List<InboxRow>, groupOf: (InboxRow) -> RowGroup?, groupsFirst: Boolean = false): List<InboxRow> {
        val groups = members(rows, groupOf)
        if (groups.isEmpty()) return rows
        if (groupsFirst) return groups.values.flatten() + rows.filter { groupOf(it) == null }
        val out = ArrayList<InboxRow>(rows.size)
        for (r in rows) {
            val g = groupOf(r)
            if (g == null) out += r else groups.remove(g.id)?.let(out::addAll)
        }
        return out
    }

    /** `threadGroupRows`, for rows whose groups are together: the heading on each group's first row, null for rows in none. */
    private fun outlines(rows: List<InboxRow>, icons: Map<String, GroupIcon>, groupOf: (InboxRow) -> RowGroup?): List<GroupOutline?> {
        val groups = members(rows, groupOf)
        val diffs = groups.mapValues { diff(it.value) }
        return rows.map { r ->
            val g = groupOf(r) ?: return@map null
            val all = groups.getValue(g.id)
            GroupOutline(if (r === all.first()) "${all.first().marks.group!!.name}  ·  ${all.size}" else null, r === all.last(), icon = icons[g.id], diff = diffs.getValue(g.id))
        }
    }

    /** `groupDifferences`. */
    private fun diff(all: List<InboxRow>): GroupDiff {
        val a = all.first()
        if (all.size == 1) return GroupDiff.NONE
        return GroupDiff(
            environment = all.any { it.key.environmentId != a.key.environmentId },
            model = all.any { it.marks.provider != a.marks.provider || it.marks.agent != a.marks.agent },
            pull = all.any { it.marks.pull?.number != a.marks.pull?.number },
            project = all.any { it.project.environmentId != a.project.environmentId || it.project.id != a.project.id },
            wake = all.any { it.time.snoozedUntil != a.time.snoozedUntil },
        )
    }

    private fun members(rows: List<InboxRow>, groupOf: (InboxRow) -> RowGroup?): LinkedHashMap<String, MutableList<InboxRow>> {
        val groups = LinkedHashMap<String, MutableList<InboxRow>>()
        for (r in rows) groupOf(r)?.let { groups.getOrPut(it.id) { ArrayList(4) } += r }
        return groups
    }

    // What a heading says and does

    /** The heading over [members]; [shown]: how many of them are listed, when a page ends in the middle of the group. */
    fun head(bucket: Bucket, outline: GroupOutline, members: List<InboxRow>, folded: Boolean, shown: Int = members.size): GroupHead {
        val group = members.first().marks.group!!.copy(icon = outline.icon)
        val wake = members.first().time.snoozedUntil.takeIf { at -> bucket == Bucket.Snoozed && at > 0 && members.all { it.time.snoozedUntil == at } } ?: 0
        return GroupHead(
            bucket, group, outline.heading.orEmpty(), members, folded, if (shown < members.size) "$shown+" else "${members.size}",
            if (folded) dot(members) else null, wake, members.flatMapTo(HashSet()) { r -> r.marks.pulls.ifEmpty { listOfNotNull(r.marks.pull?.let { "${r.project.group.ifEmpty { r.project.id }}#${it.number}" }) } }.size,
        )
    }

    private fun dot(members: List<InboxRow>): GroupDot? = members.mapNotNull { r ->
        when (r.shown?.kind) {
            RowStatusKind.Approval, RowStatusKind.Input, RowStatusKind.NeedsYou, RowStatusKind.Request -> GroupDot.Attention
            RowStatusKind.Failed, RowStatusKind.Limited -> GroupDot.Failed
            RowStatusKind.Working, RowStatusKind.Goal, RowStatusKind.SettingUp -> GroupDot.Working
            RowStatusKind.Done -> GroupDot.Unread
            else -> if (r.request != null) GroupDot.Attention else if (r.working) GroupDot.Working else null
        }
    }.minOrNull()

    /** The snoozed and the settled were set aside: their groups start folded. */
    private fun startsFolded(bucket: Bucket) = bucket == Bucket.Snoozed || bucket == Bucket.Settled

    /**
     * T3 `threadGroupCollapseKey`: the pinned and the active cannot list one group together, so they share its bare id;
     * the shelves have keys of their own, so folding there leaves the group above as it is.
     */
    private fun foldKey(bucket: Bucket, id: String) = if (startsFolded(bucket)) "${bucket.name.lowercase()}:$id" else id

    /** [toggled]: groups that stand another way than their section starts them. */
    fun isFolded(bucket: Bucket, id: String, toggled: Set<String>): Boolean =
        bucket != Bucket.NeedsYou && (foldKey(bucket, id) in toggled) != startsFolded(bucket)

    /** Groups the list does not show stay kept; the cap bounds what is stored. */
    fun toggleFold(toggled: Set<String>, bucket: Bucket, id: String): Set<String> {
        val key = foldKey(bucket, id)
        return if (key in toggled) toggled - key else (toggled + key).toList().takeLast(MOST_TOGGLED).toCollection(LinkedHashSet())
    }

    /** `listedThreadGroups`: the groups a thread can join, by name. One whose threads are all settled has to be reopened first. */
    fun joinable(rows: Collection<InboxRow>, on: Set<String>): List<RowGroup> {
        if (on.isEmpty()) return emptyList()
        return rows.filter { it.marks.group != null && it.key.environmentId in on }.groupBy { it.marks.group!!.id }.values
            .filter { all -> all.any { it.bucket != Bucket.Settled } }
            .map { all -> all.firstOrNull { it.marks.group!!.icon != null }?.marks?.group ?: all.first().marks.group!! }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /**
     * `threadGroupEdits`: what [live] becomes when the user changed [was] to [next]. What the user left alone keeps the
     * thread's own. Null when nothing changes.
     */
    fun edited(live: RowGroup, was: RowGroup, next: RowGroup): RowGroup? {
        val icon = if (next.icon == was.icon) live.icon else next.icon
        val name = if (next.name == was.name) live.name else next.name
        return RowGroup(live.id, name, icon).takeIf { it != live }
    }

    private const val MOST_TOGGLED = 200
}
