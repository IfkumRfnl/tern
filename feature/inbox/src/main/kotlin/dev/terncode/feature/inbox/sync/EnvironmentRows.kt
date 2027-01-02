package dev.terncode.feature.inbox.sync

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.LinkPhase
import dev.terncode.feature.inbox.model.ProviderBadge
import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RowGroup
import dev.terncode.feature.inbox.model.RowPlace
import dev.terncode.feature.inbox.model.RowProject
import dev.terncode.feature.inbox.model.RowPull
import dev.terncode.feature.inbox.model.RowTime
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.sortKey
import dev.terncode.protocol.model.ShellThread
import dev.terncode.sync.OlderCursor
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.shell.ShellData
import dev.terncode.sync.shell.ShellState

/** What the user did to a row and the machine has not said yet: the row shows it at once. */
sealed interface RowEdit {
    data object Settled : RowEdit
    data object Recent : RowEdit
    data class Snoozed(val until: Long) : RowEdit
    data class Pinned(val on: Boolean) : RowEdit
    data class Unread(val on: Boolean) : RowEdit
    data class Grouped(val group: RowGroup?) : RowEdit
    data class Titled(val title: String) : RowEdit
    data object Gone : RowEdit
}

/**
 * The rows of one machine, kept up with its shell: only the threads that a change names are made again, and a row that
 * comes out the same keeps its object. One thread at a time.
 */
class EnvironmentRows(val environmentId: String, private val driver: (instanceId: String) -> String?, private val now: () -> Long, private val badge: (instanceId: String) -> ProviderBadge? = { null }) {
    private var data: ShellData? = null
    private val threads = HashMap<String, ShellThread>()
    private val children = HashMap<String, HashSet<String>>()
    private val projectsById = LinkedHashMap<String, RowProject>()
    private val rows = LinkedHashMap<String, InboxRow>()
    private val texts = HashMap<String, RequestText>()
    private val edits = HashMap<String, RowEdit>()
    private val troubles = HashMap<String, String>()
    private val answers = HashMap<String, RequestAnswered>()
    private var link = LinkPhase.Connected

    /** Pull requests of which the shell says only the number, by thread, and what was asked about them since. */
    private val unknown = HashMap<String, PullRef>()
    private val asked = HashMap<PullRef, RowPull>()

    /** Threads with a message of this phone that waits to be sent. */
    private val queued = HashSet<String>()
    private val remote = HashSet<String>()
    private var captains: Map<String, CaptainWork> = emptyMap()

    /** The rows the store had, as they were stored: [link] is laid over them while they stand. */
    private val stored = HashMap<String, InboxRow>()

    /** Nothing of the machine's own is known yet: what the store had for the first frame stands. */
    var isFirst = true
        private set
    private var cut: OlderSettled? = null
    private var cutOf: Any? = null
    private var below: OlderCursor? = null
    private var isAllRead = false

    /** Settled threads that the machine has and this phone does not. */
    val older: Int get() = cut?.let { c -> maxOf(0, c.count - threads.values.count(c::holds)) } ?: 0

    /** Where the next page of them begins; null when there is none. Everything settled above it is here. */
    val frontier: OlderCursor? get() = if (isAllRead) null else cut?.let { below ?: OlderCursor(it.before, null) }

    /** A page that began at [frontier]. What the machine says by itself goes before it. */
    fun olderPage(page: List<ShellThread>, asked: Int) {
        for (t in page) if (t.id !in threads) {
            put(t)
            make(t, rows[t.id])
        }
        val last = page.lastOrNull { !it.settledAt.isNullOrEmpty() }
        if (page.size < asked || last == null) isAllRead = true else below = OlderCursor(last.settledAt.orEmpty(), last.id)
    }
    val projects: Collection<RowProject> get() = projectsById.values
    val all: Collection<InboxRow> get() = rows.values

    /** Copies that moved threads left here, and where those go on. */
    val moved: Map<String, ThreadKey> get() = movedTo
    private val movedTo = HashMap<String, ThreadKey>()

    /** Threads that moved here and have not left again, and the copies they left on other machines. */
    val cameFrom: Map<String, ThreadKey> get() = movedFrom
    private val movedFrom = HashMap<String, ThreadKey>()

    /** Tasks delegated from another thread, and that thread: T3 lists them under it when it is listed. */
    val delegated: Map<String, ThreadKey> get() = delegatedFrom
    private val delegatedFrom = HashMap<String, ThreadKey>()

    /** Here and not archived: a task delegated from it is shown under it, not as a row of its own. */
    fun isListedParent(id: String): Boolean = threads[id]?.let { it.archivedAt == null && it.deletedAt == null } == true

    fun thread(id: String): ShellThread? = threads[id]

    /** All threads the shell has here, listed or not. */
    val shellThreads: Collection<ShellThread> get() = threads.values

    fun row(id: String): InboxRow? = rows[id]

    fun project(id: String): RowProject? = projectsById[id]

    /** For the first frame. */
    fun start(stored: List<InboxRow>) {
        if (!isFirst) return
        for (row in stored) {
            this.stored[row.key.threadId] = row
            rows[row.key.threadId] = LinkOverlay.on(row, link)
            projectsById[row.project.id] = row.project
        }
    }

    /** How the machine is reached now. Rows of work it would be doing say so (T3 `resolveThreadConnectionStatus`). */
    fun link(phase: LinkPhase) {
        if (phase == link) return
        link = phase
        if (isFirst) {
            for ((id, row) in stored) rows[id] = LinkOverlay.on(row, phase)
        } else {
            for (id in rows.keys.toList()) remake(id)
        }
    }

    /** Threads of this machine with a task they delegated at work on another machine (T3 `remoteWorking`). */
    fun remoteWork(ids: Set<String>) {
        if (ids == remote) return
        val touched = (ids - remote) + (remote - ids)
        remote.clear()
        remote += ids
        touched.forEach(::remake)
    }

    /** What the threads of this machine's captains do and need, on any machine ([CaptainWatch]). */
    fun captains(next: Map<String, CaptainWork>) {
        if (next == captains) return
        val touched = (next.keys + captains.keys).filter { next[it] != captains[it] }
        captains = next
        touched.forEach(::remake)
    }

    /** Tasks of this machine delegated from a thread of another one that are at work now (T3 `delegatedChildIsWorking`). */
    fun delegatedAtWork(): List<ThreadKey> = delegatedFrom.mapNotNull { (id, from) ->
        val t = threads[id] ?: return@mapNotNull null
        from.takeIf { it.environmentId != environmentId && t.archivedAt == null && RowStatuses.delegatedIsWorking(t) }
    }

    fun shell(state: ShellState, change: ShellChange) {
        val next = state.data ?: return
        if (isFirst || change.everything || data == null) everything(next) else some(next, change)
        isFirst = false
        stored.clear()
        data = next
        if (cutOf !== next.olderSettled) {
            cutOf = next.olderSettled
            cut = OlderSettled.of(next.olderSettled)
        }
    }

    private fun everything(next: ShellData) {
        val before = HashMap(rows)
        // Pages go with the snapshot they were read below: what became of those threads since, nobody has said.
        below = null
        isAllRead = false
        rows.clear()
        threads.clear()
        unknown.clear()
        movedTo.clear()
        movedFrom.clear()
        delegatedFrom.clear()
        children.clear()
        projectsById.clear()
        for (p in next.projects) projectsById[p.id] = ShellRows.project(environmentId, p)
        for (t in next.threads) put(t)
        for (t in next.threads) make(t, before[t.id])
        texts.keys.retainAll(threads.keys)
        edits.keys.retainAll(threads.keys)
    }

    private fun some(next: ShellData, change: ShellChange) {
        val touched = HashSet(change.threads)
        for (id in change.projects) {
            val p = next.projects.firstOrNull { it.id == id }
            if (p == null) projectsById.remove(id) else projectsById[id] = ShellRows.project(environmentId, p)
            threads.values.filterTo(ArrayList()) { it.projectId == id }.mapTo(touched) { it.id }
        }
        val left = HashSet(change.threads)
        for (t in next.threads) {
            if (left.isEmpty()) break
            if (!left.remove(t.id)) continue
            parentOf(t)?.let(touched::add)
            put(t)
        }
        for (gone in left) threads.remove(gone)?.let { t ->
            parentOf(t)?.let { children[it]?.remove(gone); touched += it }
            rows.remove(gone)
            movedTo.remove(gone)
            movedFrom.remove(gone)
            unknown.remove(gone)
        }
        for (id in touched) remake(id)
    }

    private fun parentOf(t: ShellThread) = t.lineage?.parentThreadId?.takeIf { t.lineage?.relationshipToParent == "subagent" }

    private fun put(t: ShellThread) {
        threads[t.id] = t
        val to = if (t.handoff == null) null else ShellRows.movedTo(t)
        if (to == null) movedTo.remove(t.id) else movedTo[t.id] = to
        val copy = if (to != null || t.movedFrom == null) null else ShellRows.movedFrom(t)
        if (copy == null) movedFrom.remove(t.id) else movedFrom[t.id] = copy
        val from = ShellRows.delegatedFrom(t)
        if (from == null) delegatedFrom.remove(t.id) else delegatedFrom[t.id] = from
        parentOf(t)?.let { children.getOrPut(it) { HashSet() } += t.id }
        val asked = t.pendingRuntimeRequest?.id
        // Another request has another text (decision 007).
        if (texts[t.id].let { it != null && it.requestId != asked }) texts.remove(t.id)
    }

    private fun remake(id: String) {
        val t = threads[id] ?: return
        make(t, rows[id])
    }

    /** Of a thread that is not among these: one that a search found. */
    fun rowOf(t: ShellThread): InboxRow? = ShellRows.row(environmentId, t, projectsById[t.projectId] ?: RowProject(environmentId, t.projectId, "", "?", 0), now(), RowExtras.NONE, driver)

    private fun make(t: ShellThread, before: InboxRow?) {
        val project = projectsById[t.projectId] ?: RowProject(environmentId, t.projectId, "", "?", 0)
        val working = t.id in remote && !RowStatuses.ownsState(t)
        val extras = RowExtras(texts[t.id], asksOf(t.id), troubles[t.id], answers[t.id], RowLink(link, working), t.id in queued, captains[t.id])
        val made = ShellRows.row(environmentId, t, project, now(), extras, driver)
        val dressed = made?.let { dressed(t, it) }
        val row = if (dressed == null) null else edits[t.id].let { if (it == null) dressed else edited(dressed, it) }
        when {
            row == null -> rows.remove(t.id)
            row == before -> rows[t.id] = before
            else -> rows[t.id] = row
        }
    }

    /** With what the shell row does not say: whose account its agent is, and what became of its branch's pull request. */
    private fun dressed(t: ShellThread, row: InboxRow): InboxRow {
        val ref = if (row.marks.pull?.state == PullState.Unknown) PullRows.unknown(t) else null
        if (ref == null) unknown.remove(t.id) else unknown[t.id] = ref
        val pull = ref?.let(asked::get) ?: row.marks.pull
        val badge = badge(t.providerInstanceId)
        return if (badge == null && pull === row.marks.pull) row else row.withMarks(row.marks.copy(pull = pull, badge = badge))
    }

    /** The pull request of thread [id] whose state has to be asked for; also once it is known, for it changes. */
    fun unknownPull(id: String): PullRef? = unknown[id]

    /** What became of pull requests that were asked about. */
    fun pulls(found: Map<PullRef, RowPull>) {
        val new = found.filter { (ref, pull) -> asked[ref] != pull }
        if (new.isEmpty()) return
        if (asked.size > MOST_PULLS) asked.keys.retainAll(unknown.values.toHashSet())
        asked += new
        unknown.filterValues(new::containsKey).keys.toList().forEach(::remake)
    }

    private fun asksOf(id: String): ChildAsks {
        val asked = children[id]?.mapNotNull { threads[it] }?.map { ShellRows.asks(it) }.orEmpty()
        return if (ChildAsks.Approval in asked) ChildAsks.Approval else if (ChildAsks.Question in asked) ChildAsks.Question else ChildAsks.Nothing
    }

    /** Null for a row that is gone. */
    private fun edited(row: InboxRow, edit: RowEdit): InboxRow? = when (edit) {
        RowEdit.Gone -> null
        RowEdit.Settled -> moved(row, Bucket.Settled, RowTime(row.time.activityAt), now())
        RowEdit.Recent -> if (row.bucket == Bucket.Settled || row.bucket == Bucket.Snoozed) moved(row, Bucket.Recent, RowTime(row.time.activityAt)) else row
        is RowEdit.Snoozed -> moved(row, Bucket.Snoozed, RowTime(row.time.activityAt, 0, edit.until))
        is RowEdit.Pinned -> row.with(place = row.place.copy(pinned = edit.on))
        is RowEdit.Titled -> row.withTitle(edit.title)
        is RowEdit.Grouped -> row.withMarks(row.marks.copy(group = edit.group))
        is RowEdit.Unread -> row.with(place = row.place.copy(unread = edit.on))
    }

    private fun moved(row: InboxRow, to: Bucket, time: RowTime, settledAt: Long = 0) =
        row.with(row.place.copy(bucket = to, sortKey = sortKey(to, time, settledAt)), time)

    // What the phone adds

    fun edit(threadId: String, edit: RowEdit?) {
        if (edit == null) edits.remove(threadId) else edits[threadId] = edit
        remake(threadId)
    }

    fun text(threadId: String, text: RequestText?) {
        if (text == null) texts.remove(threadId) else texts[threadId] = text
        remake(threadId)
    }

    /** The threads with a message that waits for the user, and what is said about it. */
    fun troubles(next: Map<String, String>) {
        if (next == troubles) return
        val touched = next.keys + troubles.keys
        troubles.clear()
        troubles += next
        touched.forEach(::remake)
    }

    /** The threads with a message of this phone waiting to go: a settled one of them stays out of Settled (T3 `queuedThreadKeys`). */
    fun queued(next: Set<String>) {
        if (next == queued) return
        val touched = (next - queued) + (queued - next)
        queued.clear()
        queued += next
        touched.forEach(::remake)
    }

    /** The answers that were given here, by thread. */
    fun answers(next: Map<String, RequestAnswered>) {
        val touched = (next.keys + answers.keys).filter { next[it] != answers[it] }
        answers.clear()
        answers += next
        touched.forEach(::remake)
    }

    /** The drivers of the instances are known now, or are others. */
    fun marksChanged() {
        for (id in rows.keys.toList()) remake(id)
    }

    /** Rows whose request has no text yet, in the order they stand. */
    fun wanted(most: Int): List<Wanted> = rows.values
        .filter { it.bucket == Bucket.NeedsYou && it.request != null }
        .sortedByDescending { it.place.sortKey }.take(most)
        .mapNotNull { row -> row.request?.takeIf { texts[row.key.threadId]?.requestId != it.id }?.let { Wanted(row.key.threadId, it.id) } }

    data class Wanted(val threadId: String, val requestId: String)

    /** The rows that are most likely opened next: those that ask for something, then what is new, then the latest. */
    fun likeliest(most: Int): List<InboxRow> = rows.values
        .filter { it.bucket != Bucket.Snoozed && it.bucket != Bucket.Settled }
        .sortedWith(compareBy<InboxRow> { if (it.bucket == Bucket.NeedsYou) 0 else if (it.place.unread) 1 else 2 }.thenByDescending { it.time.activityAt })
        .take(most)

    private companion object {
        const val MOST_PULLS = 500
    }

    /** When the next snoozed thread wakes; 0 for none. */
    fun nextWake(): Long {
        var next = 0L
        for (row in rows.values) {
            val until = row.time.snoozedUntil
            if (row.bucket == Bucket.Snoozed && until > 0 && (next == 0L || until < next)) next = until
        }
        return next
    }

    /** Wake rows that are due and return the next deadline, or 0 for none. */
    fun wake(): Long {
        val first = nextWake()
        val at = now()
        if (first == 0L || first > at) return first
        for (row in rows.values.filter { it.bucket == Bucket.Snoozed && it.time.snoozedUntil in 1..at }) {
            val id = row.key.threadId
            if (edits[id] is RowEdit.Snoozed) edits.remove(id)
            val cached = stored[id]
            if (cached == null) {
                remake(id)
            } else {
                // No shell to remake the row from yet. A later change of link reads the stored copy again.
                val awake = moved(cached, Bucket.Recent, RowTime(cached.time.activityAt))
                stored[id] = awake
                rows[id] = LinkOverlay.on(awake, link)
            }
        }
        return nextWake()
    }
}
