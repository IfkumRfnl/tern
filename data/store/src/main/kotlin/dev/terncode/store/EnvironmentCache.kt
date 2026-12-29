package dev.terncode.store

import dev.terncode.protocol.model.ShellProject
import dev.terncode.protocol.model.ShellThread
import dev.terncode.store.cache.CacheQueries
import dev.terncode.store.cache.Project
import dev.terncode.store.cache.Shell_cursor
import dev.terncode.store.cache.Thread_shell
import dev.terncode.store.cache.Thread_snapshot
import dev.terncode.sync.SyncStore
import dev.terncode.sync.list.Chunked
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellChange
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadChange
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** The cache of one machine. Saves that wait are replaced by newer ones; what waits is also what a load finds. */
internal class EnvironmentCache(private val env: String, private val access: CacheStore.Access) : SyncStore {
    /** [change]: since what was written last. */
    private class WaitingShell(val shell: CachedShell, val change: ShellChange)

    private val waitingShell = AtomicReference<WaitingShell>()
    private val waiting = ConcurrentHashMap<String, Waiting>()

    private class Waiting(val thread: CachedThread?)

    /** What the file holds, as far as this process knows. Of the writer's thread. */
    private var written: CachedShell? = null

    // The shell

    override fun loadShell(done: (CachedShell?) -> Unit) {
        waitingShell.get()?.let { return access.answer(done, it.shell) }
        access.read("read the inbox", ::shellRows, ::shellOf, damaged = ::dropShell) { shell ->
            // The session goes on with these very objects, so the first save writes only what changed.
            if (shell != null) access.write("note the inbox") { if (written == null) written = shell }
            done(shell)
        }
    }

    private class ShellRows(val head: String, val projects: List<String>, val threads: List<String>)

    private fun shellRows(q: CacheQueries): ShellRows? {
        var head: String? = null
        val projects = ArrayList<String>()
        val threads = ArrayList<String>()
        q.shell(env, CacheSchema.CODEC) { kind, text ->
            when (kind) {
                0L -> head = text
                1L -> projects += text
                else -> threads += text
            }
        }.executeAsList()
        return head?.let { ShellRows(it, projects, threads) }
    }

    private fun shellOf(rows: ShellRows): CachedShell = ShellHead.decode(rows.head, rows.projects, rows.threads)

    private fun dropShell() = access.write("drop the inbox") {
        written = null
        it.deleteCursor(env)
        it.deleteThreads(env)
        it.deleteProjects(env)
    }

    override fun saveShell(shell: CachedShell, change: ShellChange) {
        val before = waitingShell.getAndUpdate { waits -> WaitingShell(shell, if (waits == null) change else waits.change + change) }
        if (before != null) return
        access.write("save the inbox", after = { committed -> if (!committed) written = null }) { q ->
            val next = waitingShell.getAndSet(null) ?: return@write
            writeShell(q, next.shell, next.change)
        }
    }

    /** Rows and cursor in one transaction, so the cursor never runs ahead of the rows. */
    private fun writeShell(q: CacheQueries, next: CachedShell, change: ShellChange) {
        val before = written
        // Set again only when all of it was written.
        written = null
        if (before == null) {
            q.deleteThreads(env)
            q.deleteProjects(env)
        }
        val now = access.now()
        val threads = change.threads.takeIf { before != null && !change.everything }
        val projects = change.projects.takeIf { before != null && !change.everything }
        changes(threads, before?.data?.threads, next.data.threads, ShellThread::id, { q.deleteThread(env, it) }) { q.putThread(row(it, now)) }
        changes(projects, before?.data?.projects, next.data.projects, ShellProject::id, { q.deleteProject(env, it) }) { q.putProject(Project(env, it.id, it.title, ShellHead.encode(it))) }
        if (before != null && before.data.projects !== next.data.projects) refreshProjectLines(q, before, next, threads, now)
        q.putCursor(Shell_cursor(env, next.data.sequence, CacheSchema.CODEC, ShellHead.encode(next), now))
        written = next
    }

    /** The first frame reads the project name and mark from each line. Leave the thread payloads alone. */
    private fun refreshProjectLines(q: CacheQueries, before: CachedShell, next: CachedShell, writtenIds: Set<String>?, now: Long) {
        val old = before.data.projects.associateByTo(HashMap()) { it.id }
        val changed = HashSet<String>()
        for (p in next.data.projects) {
            val was = old.remove(p.id)
            if (was == null || p.title != was.title || p.workspaceRoot != was.workspaceRoot || p.projectIcon != was.projectIcon) changed += p.id
        }
        changed += old.keys
        if (changed.isEmpty()) return
        for (t in next.data.threads) {
            if (t.projectId !in changed || writtenIds?.contains(t.id) == true) continue
            q.updateInboxLine(access.rules.columns(env, t, now).line, env, t.id)
        }
    }

    @Suppress("LongParameterList") // what there is, and what to do with it
    private inline fun <T : Any> changes(named: Set<String>?, before: Chunked<T>?, next: Chunked<T>, id: (T) -> String, remove: (String) -> Unit, put: (T) -> Unit) {
        if (named == null) return differences(before, next, id, remove, put)
        val left = HashSet(named)
        for (element in next) {
            if (left.isEmpty()) return
            if (left.remove(id(element))) put(element)
        }
        for (gone in left) remove(gone)
    }

    /** Rows that did not change are the same objects. */
    private inline fun <T : Any> differences(before: Chunked<T>?, next: Chunked<T>, id: (T) -> String, remove: (String) -> Unit, put: (T) -> Unit) {
        if (before === next) return
        val old = HashMap<String, T>((before?.size ?: 0) * 2)
        before?.forEach { old[id(it)] = it }
        for (element in next) if (old.remove(id(element)) !== element) put(element)
        for (gone in old.keys) remove(gone)
    }

    private fun row(t: ShellThread, now: Long): Thread_shell {
        val place = access.rules.columns(env, t, now)
        return Thread_shell(
            env_id = env, thread_id = t.id, location = 0, project_id = t.projectId, title = t.title, bucket = place.bucket, sort_key = place.sortKey,
            updated_at = t.updatedAt, status = t.status.wire, provider = t.providerInstanceId, unread = if (place.unread) 1 else 0,
            pinned_at = t.pinnedAt, parent_thread_id = t.lineage?.parentThreadId, line = place.line, payload = CachedShell.encodeRow(t),
        )
    }

    // Threads

    override fun loadThread(threadId: String, done: (CachedThread?) -> Unit) {
        waiting[threadId]?.let { return access.answer(done, it.thread) }
        access.read("read a thread", { snapshot(it, threadId) }, { CachedThread.decode(Blob.text(it)) }, damaged = { if (!waiting.containsKey(threadId)) removeThread(threadId) }) { thread ->
            if (thread != null) access.write("note a thread") { it.touchSnapshot(access.now(), env, threadId) }
            done(thread)
        }
    }

    private fun snapshot(q: CacheQueries, threadId: String): ByteArray? {
        val found = q.selectSnapshot(env, threadId).executeAsOneOrNull() ?: return null
        if (found.codec_version == CacheSchema.CODEC) return found.payload
        if (!waiting.containsKey(threadId)) removeThread(threadId)
        return null
    }

    /** One blob for all of it: what changed makes no difference here. */
    override fun saveThread(thread: CachedThread, change: ThreadChange) = put(thread.threadId, Waiting(thread))

    override fun removeThread(threadId: String) = put(threadId, Waiting(null))

    private fun put(threadId: String, next: Waiting) {
        if (waiting.put(threadId, next) == null) write(threadId)
    }

    private fun write(threadId: String) {
        var taken: Waiting? = null
        // One that came meanwhile has no turn of its own yet. It stays findable until it is committed.
        val done = { _: Boolean -> taken?.let { if (!waiting.remove(threadId, it)) write(threadId) } ?: Unit }
        val asked = access.write("save a thread", after = done) { q ->
            val newest = waiting[threadId] ?: return@write
            taken = newest
            if (newest.thread == null) remove(q, threadId) else save(q, newest.thread)
        }
        if (!asked) waiting.remove(threadId)
    }

    private fun remove(q: CacheQueries, threadId: String) {
        q.deleteSnapshot(env, threadId)
        q.deleteTail(env, threadId)
    }

    private fun save(q: CacheQueries, thread: CachedThread) {
        val payload = Blob.of(thread.encode())
        if (payload.size > CacheStore.MAX_BLOB) return remove(q, thread.threadId)
        val now = access.now()
        q.putSnapshot(Thread_snapshot(env, thread.threadId, thread.sequence, CacheSchema.CODEC, payload.size.toLong(), now, now, payload))
        trim(q)
    }

    /** Least recently opened first out. */
    private fun trim(q: CacheQueries) {
        var count = 0
        var bytes = 0L
        for (row in q.snapshotSizes().executeAsList()) {
            count++
            bytes += row.bytes
            if (count > MAX_THREADS || bytes > MAX_BYTES) {
                q.deleteSnapshot(row.env_id, row.thread_id)
                q.deleteTail(row.env_id, row.thread_id)
            }
        }
    }

    private companion object {
        const val MAX_THREADS = 150
        const val MAX_BYTES = 200L * 1024 * 1024
    }
}
