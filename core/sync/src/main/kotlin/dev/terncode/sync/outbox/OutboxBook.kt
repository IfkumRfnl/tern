package dev.terncode.sync.outbox

/**
 * The commands in memory and in the store. What the user does is stored first and throws when it cannot be; what happened
 * stands whether it can be stored or not, and is stored again later. A row that is behind is never ahead: it says in
 * flight where the memory knows how it ended, and is looked up after a start.
 *
 * What happens is stored at once or, when that fails, again later: the time of the next try is fixed at the failure, two
 * seconds later and then twice as much each time up to a minute, however much happens meanwhile (docs/decisions/011.8).
 */
internal class OutboxBook(private val ports: OutboxPorts) {
    private class Before(val threadId: String, val status: OutboxStatus?, val canDiscard: Boolean)

    private val entries = LinkedHashMap<String, OutboxEntry>()
    private val lanes = LinkedHashMap<String, OutboxLane>()

    /** Rows that are behind. Null: to be deleted. */
    private val behind = LinkedHashMap<String, OutboxEntry?>()

    /** What was touched, as it was. */
    private val touched = LinkedHashMap<String, Before>()
    private var places = 0L

    /** Commands that were not sent because that could not be stored. */
    private val heldUp = HashSet<String>()

    /** 0: the store is well. */
    private var pause = 0L
    private var retryAt = 0L

    /** Something could not be stored: try all of it again when [retryAt] says. */
    val isBehind: Boolean get() = heldUp.isNotEmpty() || behind.isNotEmpty()

    init { load() }

    /** Row by row: one that cannot be read takes no other with it (docs/decisions/011.4). */
    private fun load() {
        val rows = ports.store.keys().mapNotNull(::read)
        for (entry in rows) {
            // An unreadable row stands where it was stored.
            if (entry.status == OutboxStatus.Unreadable) entry.place = places else places = maxOf(places, entry.place)
        }
        for (entry in rows.sortedBy { it.place }) if (entry.status == OutboxStatus.Confirmed) behind[entry.id] = null else put(entry)
        touched.clear()
        catchUp()
    }

    /** A store that is busy fails too, so it is asked twice before a message is called unreadable. */
    private fun read(key: OutboxKey): OutboxEntry? = try {
        (once(key) ?: ports.store.read(key.commandId))?.let(OutboxRows::entry)
    } catch (e: Exception) {
        ports.problem("read a command", e)
        OutboxRows.unreadable(OutboxCommand(key.commandId, key.threadId, null, ""))
    }

    private fun once(key: OutboxKey): OutboxRow? = try {
        ports.store.read(key.commandId)
    } catch (_: Exception) {
        null
    }

    operator fun get(commandId: String): OutboxEntry? = entries[commandId]

    val ids: List<String> get() = entries.keys.toList()

    val all: Collection<OutboxEntry> get() = entries.values

    fun lane(threadId: String): OutboxLane = lanes.getOrPut(threadId) { OutboxLane(threadId) }

    fun laneOrNull(threadId: String): OutboxLane? = lanes[threadId]

    fun lanes(): List<OutboxLane> = lanes.values.toList()

    fun dropIfEmpty(lane: OutboxLane) {
        if (lane.entries.isEmpty() && !lane.mustLook) lanes.remove(lane.threadId)
    }

    fun nextPlace() = ++places

    // Memory

    private fun touch(entry: OutboxEntry) {
        if (entry.id in touched) return
        val known = entries[entry.id]
        touched[entry.id] = Before(entry.command.threadId, known?.status, known != null && lane(entry.command.threadId).canDiscard(known))
    }

    /** What is known of the thread is about to change, and with it what the user may take back. */
    inline fun changeLane(lane: OutboxLane, change: OutboxLane.() -> Unit) {
        for (entry in lane.entries) if (entry.status == OutboxStatus.Unknown || entry.status == OutboxStatus.Rejected) touch(entry)
        lane.change()
        lane.changed()
    }

    private fun put(entry: OutboxEntry) {
        touch(entry)
        val lane = lane(entry.command.threadId)
        val at = lane.entries.indexOfFirst { it.id == entry.id }
        if (at >= 0 && lane.entries[at].place == entry.place) lane.entries[at] = entry
        else {
            if (at >= 0) lane.entries.removeAt(at)
            entries.remove(entry.id)
            lane.entries += entry
        }
        entries[entry.id] = entry
        lane.changed()
    }

    private fun drop(entry: OutboxEntry) {
        touch(entry)
        entries.remove(entry.id)
        val lane = laneOrNull(entry.command.threadId) ?: return
        lane.entries.removeAll { it.id == entry.id }
        lane.changed()
    }

    /** What the store need not know: after a start it comes out the same. */
    fun note(next: OutboxEntry) = put(next)

    // The user: stored first, or it throws and nothing has changed

    fun add(new: OutboxEntry, with: List<OutboxEntry>) {
        writeAll(with + new)
        for (entry in with + new) stored(entry)
    }

    fun store(next: OutboxEntry) {
        writeAll(listOf(next))
        stored(next)
    }

    fun remove(entry: OutboxEntry) {
        ports.store.delete(entry.id)
        well()
        heldUp.remove(entry.id)
        behind.remove(entry.id)
        drop(entry)
    }

    private fun stored(entry: OutboxEntry) {
        behind.remove(entry.id)
        put(entry)
    }

    private fun writeAll(all: List<OutboxEntry>) {
        ports.store.writeAll(all.map(OutboxRows::row))
        well()
    }

    // What happened: it stands

    fun happened(next: OutboxEntry) {
        put(next)
        behind[next.id] = next
        catchUp(next.id, next)
    }

    /** Its end was seen. A row that cannot be deleted says so at least, if it can. */
    fun finish(entry: OutboxEntry) {
        drop(entry)
        behind[entry.id] = null
        heldUp.remove(entry.id)
        if (catchUp(entry.id, null)) return
        try {
            ports.store.writeAll(listOf(OutboxRows.row(entry.with { status = OutboxStatus.Confirmed; isTapped = false })))
        } catch (e: Exception) {
            ports.problem("store a command", e)
        }
    }

    /** Before it is sent. False: it was not stored and nothing has changed. Once that failed, not before it is time. */
    fun storeBefore(next: OutboxEntry, with: List<OutboxEntry>): Boolean {
        if (next.id in heldUp && !isDue()) return false
        val isStored = attempt { add(next, with) }
        if (isStored) heldUp.remove(next.id) else heldUp += next.id
        return isStored
    }

    private fun catchUp(id: String, entry: OutboxEntry?): Boolean = attempt {
        if (entry == null) ports.store.delete(id) else writeAll(listOf(entry))
        behind.remove(id)
    }

    private fun isDue(): Boolean {
        val now = ports.elapsedMillis()
        return pause == 0L || now >= retryAt || retryAt - now > LONGEST
    }

    /** Everything that can go out was tried, if it was time. What is held up after that waits for something else, which will say so. */
    fun triedAll() {
        if (isDue()) heldUp.clear()
    }

    private fun attempt(step: () -> Unit): Boolean = try {
        step()
        well()
        true
    } catch (e: Exception) {
        if (isDue()) {
            pause = if (pause == 0L) FIRST else minOf(pause * 2, LONGEST)
            retryAt = ports.elapsedMillis() + pause
        }
        ports.problem("store a command", e)
        false
    }

    private fun well() {
        pause = 0
    }

    /** Stores what could not be stored before, if it is time. */
    fun catchUp() {
        if (!isBehind || !isDue()) return
        for ((id, entry) in behind.toList()) if (!catchUp(id, entry)) return
    }

    /** In how long something that is behind is tried again. Null: nothing is. */
    fun retryIn(): Long? = when {
        !isBehind -> null
        pause == 0L -> FIRST
        else -> minOf(retryAt - ports.elapsedMillis(), LONGEST)
    }

    /** Thread and command of those whose status is another one than before, or that can be taken back now and could not, or the other way round. */
    fun takeChanged(): List<Pair<String, String>> {
        if (touched.isEmpty()) return emptyList()
        val changed = touched.filter { (id, before) ->
            val now = entries[id]
            now?.status != before.status || (now != null && lane(before.threadId).canDiscard(now) != before.canDiscard)
        }.map { (id, before) -> before.threadId to id }
        touched.clear()
        return changed
    }

    private companion object {
        const val FIRST = 2_000L
        const val LONGEST = 60_000L
    }
}
