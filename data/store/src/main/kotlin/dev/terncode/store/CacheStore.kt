package dev.terncode.store

import app.cash.sqldelight.db.SqlDriver
import dev.terncode.store.cache.CacheDb
import dev.terncode.store.cache.CacheQueries
import dev.terncode.sync.SyncStore
import java.io.Closeable
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * The cache file. All writes are done by one thread, in order, each in one transaction; reads are done by another and
 * never wait for a write (WAL). A cache that fails is no cache: reads find nothing, writes are dropped and reported.
 */
class CacheStore(
    private val files: StoreFiles,
    /** Where texts are decoded. */
    private val decode: Executor,
    private val rules: InboxRules = PlainInboxRules,
    private val problems: StoreProblems = StoreProblems { _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
) : Closeable {
    private val writer = lane("tern-store-write")
    private val reader = lane("tern-store-read")

    private class Open(val write: SqlDriver, val read: SqlDriver) {
        val writing = CacheDb(write)
        val reading = CacheDb(read).cacheQueries
    }

    private val opened = lazy {
        try {
            val write = files.openCacheWriter()
            Open(write, files.openCacheReader(write))
        } catch (e: Exception) {
            problems.happened("open the cache", e)
            null
        }
    }
    private val open: Open? get() = opened.value

    private fun lane(name: String): ExecutorService = Executors.newSingleThreadExecutor { Thread(it, name).apply { isDaemon = true } }

    /** The cache of one machine. Its answers come on [sync], the thread of that machine. */
    fun environment(environmentId: String, sync: Executor): SyncStore = EnvironmentCache(environmentId, Access(sync))

    /** What one machine's cache needs of this one. */
    internal inner class Access(private val sync: Executor) {
        val rules: InboxRules get() = this@CacheStore.rules

        fun now() = this@CacheStore.now()

        /** [after] is told, on the writer's thread, whether [work] was committed. */
        fun write(what: String, after: (Boolean) -> Unit = {}, work: (CacheQueries) -> Unit) = submit(writer, what) {
            val committed = try {
                open?.writing?.let { db -> db.transaction { work(db.cacheQueries) } } != null
            } catch (e: Exception) {
                problems.happened(what, e)
                false
            }
            after(committed)
        }

        /** [load] on the reader's thread, then [read] on the decode pool. [done] gets null when any of it failed, and then [damaged] is called. */
        fun <R : Any, T : Any> read(what: String, load: (CacheQueries) -> R?, read: (R) -> T?, damaged: () -> Unit, done: (T?) -> Unit) {
            val asked = submit(reader, what) {
                val found = try {
                    open?.reading?.let(load)
                } catch (e: Exception) {
                    problems.happened(what, e)
                    null
                }
                if (found == null) answer(done, null) else decode.execute { answer(done, decoded(what, found, read, damaged)) }
            }
            if (!asked) answer(done, null)
        }

        private fun <R : Any, T : Any> decoded(what: String, found: R, read: (R) -> T?, damaged: () -> Unit): T? {
            val value = try {
                read(found)
            } catch (e: Exception) {
                problems.happened(what, e)
                null
            } catch (_: OutOfMemoryError) {
                // It would be the same at the next start.
                problems.happened(what, IllegalStateException("too large"))
                null
            }
            if (value == null) damaged()
            return value
        }

        fun <T> answer(done: (T) -> Unit, value: T) {
            try {
                sync.execute { done(value) }
            } catch (_: RejectedExecutionException) {
                // The machine's thread has ended: nobody waits.
            }
        }
    }

    private fun submit(lane: ExecutorService, what: String, task: () -> Unit): Boolean = try {
        lane.execute(task)
        true
    } catch (e: RejectedExecutionException) {
        problems.happened(what, e)
        false
    }

    /** For the first frame: the screen, the first rows of the inbox, and the tail of the thread that was open. */
    fun launch(renderVersion: Long, rows: Long = LAUNCH_ROWS): Future<LaunchState> = reader.submit<LaunchState> {
        try {
            open?.reading?.let { readLaunch(it, renderVersion, rows) }
        } catch (e: Exception) {
            problems.happened("read the launch state", e)
            null
        } ?: LaunchState(null, emptyList(), null)
    }

    private fun readLaunch(q: CacheQueries, renderVersion: Long, rows: Long): LaunchState {
        val screen = q.selectValue(LaunchCodec.KEY).executeAsOneOrNull()?.let(LaunchCodec::decode)
        val tail = if (screen?.environmentId == null || screen.threadId == null) null else q.selectTail(screen.environmentId, screen.threadId, renderVersion) { sequence, anchor, payload ->
            ThreadTail(sequence, renderVersion, anchor, payload)
        }.executeAsOneOrNull()
        return LaunchState(screen, q.inbox(rows, ::inboxRow).executeAsList(), tail)
    }

    @Suppress("LongParameterList") // the columns of the query
    private fun inboxRow(
        env: String, thread: String, project: String, title: String, bucket: Long, sortKey: Long, updatedAt: String, status: String,
        provider: String, unread: Long, pinnedAt: String?, parent: String?, line: String,
    ) = StoredInboxRow(env, thread, project, title, InboxColumns(bucket, sortKey, unread != 0L, line), StoredRowAbout(updatedAt, status, provider, pinnedAt, parent))

    fun saveLaunch(screen: LaunchScreen) = plain("save the launch state") { it.putValue(LaunchCodec.KEY, LaunchCodec.encode(screen)) }

    /** Too large for a row of Android means: drawn anew next time. */
    fun saveTail(environmentId: String, threadId: String, tail: ThreadTail) = plain("save a tail") {
        if (tail.payload.size > MAX_BLOB) it.deleteTail(environmentId, threadId)
        else it.putTail(dev.terncode.store.cache.Thread_tail(environmentId, threadId, tail.sequence, tail.renderVersion, tail.scrollAnchor, tail.payload))
    }

    /** The machine was removed from the phone. */
    fun removeEnvironment(environmentId: String) = plain("remove a machine") {
        it.deleteCursor(environmentId)
        it.deleteThreads(environmentId)
        it.deleteProjects(environmentId)
        it.deleteSnapshots(environmentId)
        it.deleteTails(environmentId)
        // The first frame must not be that of a thread that is gone.
        if (it.selectValue(LaunchCodec.KEY).executeAsOneOrNull()?.let(LaunchCodec::decode)?.environmentId == environmentId) it.deleteValue(LaunchCodec.KEY)
    }

    private fun plain(what: String, work: (CacheQueries) -> Unit) = Access { it.run() }.write(what, work = work)

    /** Returns when everything that was asked for before is written. */
    fun flush() {
        writer.submit { }.get()
    }

    override fun close() {
        for (lane in listOf(writer, reader)) {
            lane.shutdown()
            lane.awaitTermination(CLOSE_SECONDS, TimeUnit.SECONDS)
        }
        if (opened.isInitialized()) open?.let {
            if (it.read !== it.write) it.read.close()
            it.write.close()
        }
    }

    internal companion object {
        const val LAUNCH_ROWS = 40L

        /** Android reads a row through a window of 2 MB. */
        const val MAX_BLOB = 1_500_000
        private const val CLOSE_SECONDS = 10L
    }
}
