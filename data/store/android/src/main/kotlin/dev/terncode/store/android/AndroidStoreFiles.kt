package dev.terncode.store.android

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.TransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dev.terncode.store.CacheSchema
import dev.terncode.store.StoreFiles
import dev.terncode.store.ThreadTail
import dev.terncode.store.cache.CacheDb
import dev.terncode.store.user.UserDb

/**
 * The two files of the store. Opening does disk work: never on the main thread.
 *
 * The user file must be left out of backups: its tokens cannot be opened on another phone.
 */
class AndroidStoreFiles(private val context: Context) : StoreFiles {
    override fun openUser(): SqlDriver {
        val driver = AndroidSqliteDriver(UserDb.Schema, context, USER_FILE, callback = UserFile(), useNoBackupDirectory = true)
        // Opens the file; a schema of a newer app throws, and nothing is deleted.
        check(synchronous(driver) == FULL) { "the user file is not written through" }
        return driver
    }

    /** Asked inside a transaction, so on the one connection that writes. */
    private fun synchronous(driver: AndroidSqliteDriver): Long {
        var mode = -1L
        object : TransacterImpl(driver) {}.transaction {
            mode = driver.executeQuery(null, "PRAGMA synchronous", { cursor -> QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: -1L else -1L) }, 0).value
        }
        return mode
    }

    override fun cacheBytes(): Long = listOf("", "-wal", "-shm").sumOf { context.getDatabasePath(CACHE_FILE + it).length() }

    override fun openCacheWriter(): SqlDriver = try {
        openCache()
    } catch (_: RuntimeException) {
        context.deleteDatabase(CACHE_FILE)
        openCache()
    }

    @Volatile
    private var cache: AndroidSqliteDriver? = null

    /**
     * The tail of any thread, for its first frame (the launch state has only that of the last one). Null before the cache
     * was opened. Any thread but the main one.
     */
    fun tail(environmentId: String, threadId: String, renderVersion: Long): ThreadTail? {
        val driver = cache ?: return null
        return CacheDb(driver).cacheQueries.selectTail(environmentId, threadId, renderVersion) { sequence, anchor, payload ->
            ThreadTail(sequence, renderVersion, anchor, payload)
        }.executeAsOneOrNull()
    }

    private fun openCache(): AndroidSqliteDriver {
        val driver = AndroidSqliteDriver(CacheDb.Schema, context, CACHE_FILE, callback = CacheFile())
        // Opens the file.
        driver.executeQuery(null, "SELECT count(*) FROM kv", { QueryResult.Value(it.next().value) }, 0)
        cache = driver
        return driver
    }

    /** Android's own pool reads on other connections while the first one writes. */
    override fun openCacheReader(writer: SqlDriver): SqlDriver = writer

    private class UserFile : AndroidSqliteDriver.Callback(UserDb.Schema) {
        override fun onConfigure(db: SupportSQLiteDatabase) {
            db.enableWriteAheadLogging()
        }

        override fun onOpen(db: SupportSQLiteDatabase) {
            // Android's default for WAL is NORMAL, which a power cut can cost the last commits.
            db.execSQL("PRAGMA synchronous = FULL")
        }

        override fun onCorruption(db: SupportSQLiteDatabase) {
            // The default deletes the file. A message must not go that way: opening fails, and the user is told.
            error("the user file is damaged")
        }
    }

    private class CacheFile : AndroidSqliteDriver.Callback(CacheDb.Schema) {
        override fun onConfigure(db: SupportSQLiteDatabase) {
            db.enableWriteAheadLogging()
        }

        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("a cache of version $oldVersion")

        override fun onDowngrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = error("a cache of version $oldVersion")
    }

    private companion object {
        const val USER_FILE = "user.db"
        const val CACHE_FILE = "cache.db"
        const val FULL = 2L

        init {
            check(CacheDb.Schema.version == CacheSchema.VERSION) { "the cache's version is that of its schema" }
        }
    }
}
