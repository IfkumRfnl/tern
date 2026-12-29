package dev.terncode.testing.outbox

/** The moments at which the process can end: every store call and every send counts twice, before and after. */
internal class CrashPoints {
    var at = -1
    val passed = ArrayList<String>()

    fun pass(where: String) {
        passed += where
        if (passed.size - 1 == at) throw SimulatedCrash(where)
    }
}

/** The store of a world. It survives every crash of the outbox. */
class WorldDisk internal constructor(private val world: OutboxWorld, private val points: CrashPoints) : OutboxStore {
    private val rows = LinkedHashMap<String, StoredCommand>()

    /** The store fails the calls (writes and deletes, counted from 0 since the start) for which this is true. */
    var fails: (Int) -> Boolean = { false }
    var calls = 0
        private set

    /** When calls failed. */
    val failures = ArrayList<Long>()

    /** The rows a test put into the store itself. */
    val injected = HashMap<String, StoredCommand>()

    /** Rows that are there and cannot be read (011.4); everything else about them works. */
    val unreadable = HashSet<String>()

    /** Those that an outbox was told of since the process started. */
    internal val foundUnreadable = HashSet<String>()

    private fun call(what: String, change: () -> Unit) {
        if (fails(calls++)) {
            failures += world.now
            throw StoreFailed(what)
        }
        points.pass("before $what")
        change()
        points.pass("after $what")
    }

    override fun write(row: StoredCommand) = writeAll(listOf(row))

    override fun writeAll(rows: List<StoredCommand>) {
        rows.forEach { world.rules.writing(it.command.commandId) }
        call("write") { rows.forEach(::put) }
        rows.forEach { world.rules.wrote(it.command.commandId) }
    }

    private fun put(row: StoredCommand) {
        val id = row.command.commandId
        rows[id]?.let { if (it.command != row.command) world.fail("the stored command $id changed") }
        rows[id] = row
    }

    override fun delete(commandId: String) = call("delete") { rows.remove(commandId) }

    override fun readAll(): List<StoredCommand> {
        unreadable.firstOrNull { it in rows }?.let { throw RowUnreadable(it) }
        return rows.values.toList()
    }

    override fun keys(): List<RowKey> = rows.values.map { RowKey(it.command.commandId, it.command.threadId) }

    override fun read(commandId: String): StoredCommand? {
        val row = rows[commandId]
        if (row == null || commandId !in unreadable) return row
        foundUnreadable += commandId
        world.rules.unreadable(setOf(commandId))
        throw RowUnreadable(commandId)
    }

    operator fun get(commandId: String): StoredCommand? = rows[commandId]

    val ids: Set<String> get() = rows.keys.toSet()

    /** A row that was damaged since, or written by another version of the app. The outbox finds it at its next start. */
    fun inject(row: StoredCommand) {
        injected[row.command.commandId] = row
        world.rules.accept(row.command.commandId, row.command.threadId)
        rows[row.command.commandId] = row
    }
}
