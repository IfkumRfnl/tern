package dev.terncode.store.jvm

import app.cash.sqldelight.Query
import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.jdbc.ConnectionManager
import app.cash.sqldelight.driver.jdbc.JdbcDriver
import dev.terncode.store.CacheSchema
import dev.terncode.store.StoreFiles
import dev.terncode.store.cache.CacheDb
import dev.terncode.store.user.UserDb
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

/** One connection for as long as the driver lives; SQLDelight's own opens one per statement. One thread at a time. */
class OneConnection(private val connection: Connection) : JdbcDriver() {
    override var transaction: ConnectionManager.Transaction? = null

    override fun getConnection(): Connection = connection

    override fun closeConnection(connection: Connection) = Unit

    override fun Connection.beginTransaction() = command("BEGIN IMMEDIATE")

    override fun Connection.endTransaction() = command("COMMIT")

    override fun Connection.rollbackTransaction() = command("ROLLBACK")

    private fun command(sql: String) {
        connection.createStatement().use { it.execute(sql) }
    }

    override fun addListener(vararg queryKeys: String, listener: Query.Listener) = Unit

    override fun removeListener(vararg queryKeys: String, listener: Query.Listener) = Unit

    override fun notifyListeners(vararg queryKeys: String) = Unit

    override fun close() = connection.close()

    fun pragma(name: String): String = connection.createStatement().use { s ->
        s.executeQuery("PRAGMA $name").use {
            it.next()
            it.getString(1)
        }
    }
}

/** The two files of the store in [directory], through SQLite's JDBC driver: for the PC only. */
class JvmStoreFiles(private val directory: File) : StoreFiles {
    val user = File(directory, "user.db")
    val cache = File(directory, "cache.db")

    override fun openUser(): OneConnection = connect(user, "FULL") { prepare(it, UserDb.Schema) }

    /** Never deletes: a version from a newer app is an error. */
    private fun prepare(driver: OneConnection, schema: SqlSchema<QueryResult.Value<Unit>>) {
        val version = driver.pragma("user_version").toLong()
        check(version <= schema.version) { "the user file has version $version, this app knows ${schema.version}" }
        if (version < schema.version) set(driver, schema.version) { if (version == 0L) schema.create(driver) else schema.migrate(driver, version, schema.version) }
    }

    override fun openCacheWriter(): OneConnection = try {
        openCache()
    } catch (_: Exception) {
        for (suffix in listOf("", "-wal", "-shm")) File(cache.path + suffix).delete()
        openCache()
    }

    private fun openCache(): OneConnection = connect(cache, "NORMAL") { driver ->
        val version = driver.pragma("user_version").toLong()
        check(version == 0L || version == CacheSchema.VERSION) { "a cache of version $version" }
        if (version == 0L) set(driver, CacheSchema.VERSION) { CacheDb.Schema.create(driver) }
    }

    override fun openCacheReader(writer: SqlDriver): OneConnection = connect(cache, "NORMAL") { }

    /** Windows lets go of the files of a killed process a little after it has ended. */
    private fun connect(file: File, synchronous: String, prepare: (OneConnection) -> Unit): OneConnection {
        directory.mkdirs()
        repeat(RETRIES) {
            try {
                return open(file, synchronous, prepare)
            } catch (e: SQLException) {
                if ("SQLITE_IOERR" !in e.message.orEmpty()) throw e
                Thread.sleep(RETRY_MILLIS)
            }
        }
        return open(file, synchronous, prepare)
    }

    private fun open(file: File, synchronous: String, prepare: (OneConnection) -> Unit): OneConnection {
        val connection = DriverManager.getConnection("jdbc:sqlite:${file.path}")
        try {
            connection.createStatement().use { s ->
                s.execute("PRAGMA busy_timeout = 5000")
                s.execute("PRAGMA journal_mode = WAL")
                s.execute("PRAGMA synchronous = $synchronous")
            }
            return OneConnection(connection).also(prepare)
        } catch (e: Exception) {
            connection.close()
            throw e
        }
    }

    /** The tables and their version in one transaction: a file is of no version or of a whole one. */
    private fun set(driver: OneConnection, version: Long, work: () -> Unit) = Transactions(driver).transaction {
        work()
        driver.execute(null, "PRAGMA user_version = $version", 0)
    }

    private class Transactions(driver: SqlDriver) : TransacterImpl(driver)

    private companion object {
        const val RETRIES = 20
        const val RETRY_MILLIS = 50L
    }
}
