package dev.terncode.store

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import dev.terncode.store.user.UserDb
import dev.terncode.sync.ConnectMark
import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxKey
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStore
import java.io.Closeable

/** A machine the phone was paired with. [routesJson] is the caller's own. */
data class EnvironmentRecord(
    val id: String,
    val label: String,
    val routesJson: String,
    val tint: Long = 0,
    val isEnabled: Boolean = true,
    val descriptor: MachineRecord = MachineRecord(),
    val updatedAt: Long = 0,
)

data class MachineRecord(val json: String? = null, val serverVersion: String? = null, val lastOkRoute: String? = null)

/**
 * The user file. Calls come from several threads, one at a time, and a call has happened when it returns. Failures are
 * thrown: the caller must know that a message is not stored.
 *
 * What is deleted or replaced is overwritten in the file (docs/decisions/011.10): messages that were taken back, tokens.
 */
class UserStore(private val driver: SqlDriver) : Closeable {
    private val db = UserDb(driver)
    private val queries get() = db.userQueries
    private val lock = Any()

    /** Whether the file does that. */
    val overwritesDeleted: Boolean

    init {
        // In a transaction, so on the one connection that writes, also where others read.
        var mode = -1L
        db.transaction {
            mode = driver.executeQuery(null, "PRAGMA secure_delete = ON", { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: -1L else -1L) }, 0).value
        }
        overwritesDeleted = mode == 1L
    }

    /** The outbox of one machine (core/sync/THREATS.md). */
    fun outbox(environmentId: String): OutboxStore = Rows(environmentId)

    private inner class Rows(private val environmentId: String) : OutboxStore {
        /** Two statements, because `REPLACE` would give the row a new place in the order. The content never changes. */
        override fun writeAll(rows: List<OutboxRow>) = synchronized(lock) {
            db.transaction { rows.forEach(::write) }
        }

        private fun write(row: OutboxRow) {
            val c = row.command
            if (queries.setOutboxState(row.state, c.commandId, environmentId).value == 0L) {
                queries.addOutbox(c.commandId, environmentId, c.threadId, c.messageId, c.payload, row.state)
            }
        }

        override fun delete(commandId: String) = synchronized(lock) {
            queries.deleteOutbox(commandId, environmentId)
            Unit
        }

        override fun readAll(): List<OutboxRow> = synchronized(lock) { queries.outboxRows(environmentId, ::row).executeAsList() }

        /** Without the texts: one that does not fit into Android's cursor window fails the query it is part of. */
        override fun keys(): List<OutboxKey> = synchronized(lock) { queries.outboxKeys(environmentId, ::OutboxKey).executeAsList() }

        override fun read(commandId: String): OutboxRow? = synchronized(lock) { queries.outboxRow(commandId, environmentId, ::row).executeAsOneOrNull() }

        private fun row(id: String, thread: String, message: String?, payload: String, state: String) = OutboxRow(OutboxCommand(id, thread, message, payload), state)
    }

    fun environments(): List<EnvironmentRecord> = synchronized(lock) {
        queries.envs { id, label, tint, enabled, routes, descriptor, version, route, at ->
            EnvironmentRecord(id, label, routes, tint, enabled != 0L, MachineRecord(descriptor, version, route), at)
        }.executeAsList()
    }

    fun putEnvironment(e: EnvironmentRecord) = synchronized(lock) {
        val row = with(e.descriptor) { dev.terncode.store.user.Env(e.id, e.label, e.tint, if (e.isEnabled) 1 else 0, e.routesJson, json, serverVersion, lastOkRoute, e.updatedAt) }
        queries.putEnv(row)
        Unit
    }

    /** What [next] makes of the stored record and of how many there are, with nobody in between. Null leaves it as it is. */
    fun changeEnvironment(environmentId: String, next: (EnvironmentRecord?, Int) -> EnvironmentRecord?): EnvironmentRecord? = synchronized(lock) {
        val all = environments()
        next(all.firstOrNull { it.id == environmentId }, all.size)?.also(::putEnvironment)
    }

    /** With the secrets of the machine, in one step. Messages that were not delivered stay until the user drops them. */
    fun removeEnvironment(environmentId: String, secretKeys: List<String>) = synchronized(lock) {
        db.transaction {
            secretKeys.forEach(queries::deleteSecret)
            queries.deleteEnv(environmentId)
        }
    }

    /** The same, and its messages with it. [MachineRemoval] does all of it. */
    internal fun removeAll(environmentId: String, secretKeys: List<String>) = synchronized(lock) {
        db.transaction {
            secretKeys.forEach(queries::deleteSecret)
            queries.deleteOutboxOf(environmentId)
            queries.deleteConnecting(environmentId)
            queries.deleteEnv(environmentId)
        }
    }

    /** Says that [environmentId] is being connected, for the next process if this one dies meanwhile. */
    fun connectMark(environmentId: String): ConnectMark = object : ConnectMark {
        override val isSet: Boolean get() = synchronized(lock) { queries.isConnecting(environmentId).executeAsOne() > 0 }

        override fun set() = synchronized(lock) {
            queries.putConnecting(environmentId)
            Unit
        }

        override fun clear() = synchronized(lock) {
            queries.deleteConnecting(environmentId)
            Unit
        }
    }

    fun secret(key: String): Sealed? = synchronized(lock) {
        queries.selectSecret(key) { iv, text -> Sealed(iv, text) }.executeAsOneOrNull()
    }

    fun putSecret(key: String, sealed: Sealed) = synchronized(lock) {
        queries.putSecret(key, sealed.iv, sealed.ciphertext)
        Unit
    }

    fun deleteSecret(key: String) = synchronized(lock) {
        queries.deleteSecret(key)
        Unit
    }

    /** [prefix] ends in a colon. */
    fun secretKeys(prefix: String): List<String> = synchronized(lock) { queries.secretKeys(prefix, after(prefix)).executeAsList() }

    /** In one step. */
    fun deleteSecrets(prefix: String) = synchronized(lock) {
        queries.deleteSecrets(prefix, after(prefix))
        Unit
    }

    /** The first text that no longer starts with it. */
    private fun after(prefix: String): String {
        require(prefix.endsWith(':')) { "not a prefix" }
        return prefix.dropLast(1) + ';'
    }

    override fun close() = synchronized(lock) { driver.close() }
}
