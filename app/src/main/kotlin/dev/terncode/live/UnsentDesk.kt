// The Unsent section follows T3 Code apps/mobile/src/state/pending-new-tasks-model.ts (buildPendingNewTasks),
// state/thread-outbox-manager.ts (a queued creation is on the disk until it is delivered or removed) and
// features/home/usePendingTaskListActions.ts at 2fe9f9329 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.model.Draft
import dev.terncode.feature.composer.model.Mention
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.UnsentTask
import dev.terncode.feature.inbox.model.orderUnsent
import dev.terncode.feature.inbox.model.unsentTitle
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A new thread that waits for its machine: T3's queued creation. [payload] is the `orchestration.launchThread` it sends. */
internal data class QueuedLaunch(
    val key: ThreadKey,
    val messageId: String,
    val draft: Draft,
    val payload: JsonObject,
    val switch: String?,
    val folder: String,
    val pull: String?,
    val createdAt: Long,
) {
    val projectId: String get() = payload["projectId"]?.jsonPrimitive?.contentOrNull.orEmpty()

    /** The branch it starts on, or from. */
    val branch: String?
        get() = (payload["workspaceStrategy"] as? JsonObject)?.let { it["branch"] ?: it["baseRef"] }?.jsonPrimitive?.contentOrNull
}

/** A missing launch frees its files. A launch that could not be read still owns them. */
internal enum class LaunchState { Absent, Queued, Unreadable }

/**
 * The home list's "Unsent": new threads queued for a machine that is not there, which stay on the disk until they are
 * sent, refused or deleted, and come back after the app was killed; and the new thread's draft. Any thread.
 */
internal class UnsentDesk(private val folder: File, private val backend: Backend) {
    private val queued = LinkedHashMap<String, QueuedLaunch>()

    /** Their machine is back: they are on their way and not listed any more (T3 isQueuedCreationSending). */
    private val sending = HashSet<String>()

    /** The creations that wait in the outbox of each machine that is not there. */
    private val outbox = java.util.concurrent.ConcurrentHashMap<String, List<OutboxLaunch>>()
    private val looking = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private var isRead = false
    private var cannotList = false
    private val unread = HashSet<String>()

    /** Recovered by [settle] or waiting for a second attempt to delete. Listed, but never sent in this process. */
    private val resting = HashSet<String>()

    /** Files that this process wrote: nothing an earlier one left. */
    private val own = HashSet<String>()
    private val buried = BuriedLaunches(File(folder.parentFile, folder.name + "-gone"))

    /** What an earlier process left. Off the main thread. */
    private fun load() = synchronized(queued) {
        if (isRead) return@synchronized
        isRead = true
        list()
        if (cannotList || unread.isNotEmpty()) backend.notice("Some unsent tasks could not be read. Close the app and open it again.")
    }

    /** Under the lock. */
    private fun list() {
        val files = folder.listFiles()
        cannotList = files == null && !Files.notExists(folder.toPath())
        if (files != null) buried.keepOnly(files.mapTo(HashSet()) { it.name })
        for (file in files.orEmpty()) if (!file.name.endsWith(".new") && file.name !in own) take(file)
    }

    /** Under the lock. A launch of a machine that was taken off goes here, before anything can wake it. */
    private fun take(file: File) {
        val q = WholeFile(file).read(::read)
        val isBuried = q?.let { buried.has(file.name, it.key.environmentId) }
        if (q == null || isBuried == null) {
            unread += file.name
            return
        }
        unread -= file.name
        if (isBuried) delete(q.messageId, q.key.environmentId)
        else if (queued.putIfAbsent(q.messageId, q) == null) asleep += q.messageId
    }

    /** Looks again at what could not be read, and sends nothing of it: a machine may be about to go. False: nobody knows what waits. Off the main thread. */
    fun settle(): Boolean {
        load()
        val isListed = synchronized(queued) {
            val before = asleep.toSet()
            if (cannotList) list() else for (name in unread.toList()) take(File(folder, name))
            resting += asleep - before
            !cannotList
        }
        publish()
        return isListed
    }

    /** Whether every launch is known by its machine, after [settle]. */
    val isAllRead: Boolean get() = synchronized(queued) { !cannotList && unread.isEmpty() }

    /**
     * Before removing the machine, cover both its known launches and any unread ones that might be its.
     * Deleting even a readable file can fail later, when it is too late to keep the machine paired.
     */
    fun bury(environmentId: String): Boolean {
        val (unknown, known) = synchronized(queued) {
            unread.toList() to queued.values.filter { it.key.environmentId == environmentId }.map { it.messageId }
        }
        return buried.add(unknown + known.map(::hashOf), environmentId)
    }

    /** One that stays on the disk all the same is not to come back in the next process. */
    private fun delete(messageId: String, environmentId: String): Boolean {
        val file = File(folder, hashOf(messageId))
        return file.delete() || Files.notExists(file.toPath()) || buried.add(listOf(file.name), environmentId)
    }

    /** Off the main thread, once: what an earlier process left waits again. */
    fun start() {
        load()
        backend.inbox.unsentDiscard = ::discard
        backend.drafts.changed = ::publish
        backend.inbox.observe(::seen)
        seen()
    }

    /** Left by an earlier process and not waiting again yet: their machine is not in the inbox yet (it would count as taken off). */
    private val asleep = HashSet<String>()

    /** Held while a launch goes from [asleep] to its thread's [Sends]: one that is deleted meanwhile is at one of the two. */
    private val waking = Any()

    private fun wake(present: Set<String>) = synchronized(waking) {
        val due = synchronized(queued) {
            queued.values.filter { it.messageId in asleep && it.messageId !in resting && it.key.environmentId in present }.also { d -> asleep -= d.map { it.messageId }.toSet() }
        }
        for (q in due) backend.sends(q.key).resume(q)
    }

    /** It waits; on the disk before it is listed. False: it could not be written, and lives in memory only. */
    fun queued(launch: QueuedLaunch): Boolean {
        if (backend.isGone(launch.key.environmentId)) return true
        val kept = synchronized(queued) { queued[launch.messageId]?.createdAt }?.let { launch.copy(createdAt = it) } ?: launch
        val name = hashOf(kept.messageId)
        synchronized(queued) { own += name }
        // Sent once more after it had ended: what was said of the old file does not count for this one, and does while that is still there.
        val isWritten = file(kept.messageId).write { write(it, kept) } && buried.lift(name, kept.key.environmentId)
        synchronized(queued) {
            queued[kept.messageId] = kept
            sending -= kept.messageId
        }
        if (backend.isGone(kept.key.environmentId)) forget(kept.key.environmentId) else publish()
        return isWritten
    }

    /** The file name identifies the message even when its contents cannot be read. Off the main thread. */
    fun state(messageId: String): LaunchState {
        load()
        return synchronized(queued) {
            when {
                messageId in queued -> LaunchState.Queued
                cannotList || unread.isNotEmpty() && hashOf(messageId) in unread -> LaunchState.Unreadable
                else -> LaunchState.Absent
            }
        }
    }

    fun sending(messageId: String) {
        synchronized(queued) {
            if (messageId !in queued) return
            sending += messageId
        }
        publish()
    }

    private fun unlist(messageId: String) = synchronized(queued) {
        asleep -= messageId
        resting -= messageId
        sending -= messageId
        queued.remove(messageId)
    }

    /** Sent or refused. */
    fun done(messageId: String) {
        val was = unlist(messageId) ?: return
        if (!delete(was.messageId, was.key.environmentId)) backend.notice("The task could not be cleared from this phone. It may return when the app restarts")
        publish()
    }

    /** How many wait for that machine outside its outbox. Not on the main thread. */
    fun count(environmentId: String): Int {
        load()
        return synchronized(queued) { queued.values.count { it.key.environmentId == environmentId } }
    }

    /** The machine is taken off the phone. Not on the main thread. */
    fun forget(environmentId: String) {
        val gone = synchronized(queued) {
            queued.values.filter { it.key.environmentId == environmentId }.map { it.messageId }.onEach { unlist(it) }
        }
        for (id in gone) delete(id, environmentId)
        outbox.remove(environmentId)
        publish()
    }

    /** After the user said yes (T3 confirmDeletePendingTask). Main thread. */
    fun discard(key: String) {
        if (key == DRAFT) {
            backend.attachments.discard(Drafts.NEW)
            backend.contexts.clear(ContextDesk.NEW)
            backend.drafts.discard(Drafts.NEW)
            return publish()
        }
        val id = key.removePrefix(PENDING)
        outbox.values.flatten().firstOrNull { it.messageId == id }?.let { return MessageOrders(backend, backend.sends(it.key)) { }.discard(id, isTold = false) }
        val launch = synchronized(queued) { queued[id] } ?: return publish()
        val isTaken = synchronized(waking) {
            synchronized(queued) { asleep.remove(id) } || backend.sends(launch.key).stopWaiting(id)
        }
        when {
            !isTaken -> backend.notice("It is being sent already")
            !delete(id, launch.key.environmentId) -> {
                // Keep its files and the Delete action. A reconnect must not start it while the user retries.
                synchronized(queued) {
                    if (id in queued) {
                        asleep += id
                        resting += id
                    }
                }
                backend.notice("The task could not be deleted. Try again before closing the app or it may be sent after a restart")
            }
            else -> {
                unlist(id)
                backend.words.drop(id)
                backend.attachments.dropped(id, launch.key.environmentId, backend.attachments.of(id))
            }
        }
        publish()
    }

    /** What the list shows now. */
    fun tasks(): List<UnsentTask> {
        val projects = backend.inbox.state.value.projects
        val waiting = synchronized(queued) { queued.values.filter { it.messageId !in sending } }
        val tasks = waiting.mapTo(ArrayList()) { q ->
            UnsentTask(PENDING + q.messageId, false, unsentTitle(q.draft.text, 0), q.key.environmentId, q.key.threadId, projects.firstOrNull { it.environmentId == q.key.environmentId && it.id == q.projectId }, q.branch, q.createdAt)
        }
        for (o in outbox.values.flatten()) {
            tasks += UnsentTask(PENDING + o.messageId, false, unsentTitle(o.text, 0), o.key.environmentId, o.key.threadId, projects.firstOrNull { it.environmentId == o.key.environmentId && it.id == o.projectId })
        }
        val draft = backend.drafts[Drafts.NEW].takeIf { it.text.isNotBlank() } ?: return orderUnsent(tasks)
        val last = backend.prefs.lastProject
        val project = last?.let { p -> projects.firstOrNull { it.environmentId == p.environmentId && it.id == p.projectId } }
        return orderUnsent(tasks + UnsentTask(DRAFT, true, unsentTitle(draft.text, 0), project?.environmentId.orEmpty(), project = project))
    }

    private val shown = NewestWins { backend.inbox.unsent(tasks()) }

    private fun publish() = shown.ask()

    /** The inbox is another: what waits in the outbox of a machine that is not there is looked up again, on its own thread. */
    private fun seen() {
        val environments = backend.inbox.state.value.environments
        wake(environments.mapTo(HashSet()) { it.id })
        for (e in environments) {
            if (e.link.online) {
                outbox.remove(e.id)
                continue
            }
            val machine = backend.machine(e.id) ?: continue
            if (!looking.add(e.id)) continue
            val posted = machine.post {
                // Before it looks: what changes from here on is looked up once more.
                looking -= e.id
                val found = outboxLaunchesOf(machine, e.id) { backend.inbox.row(it) != null }
                val isOther = outbox.put(e.id, found) != found
                if (backend.isGone(e.id)) forget(e.id) else if (isOther) publish()
            }
            if (!posted) looking -= e.id
        }
        publish()
    }

    private fun file(messageId: String) = WholeFile(File(folder, hashOf(messageId)))

    private fun write(data: DataOutputStream, q: QueuedLaunch) {
        data.writeInt(VERSION)
        for (text in listOf(q.key.environmentId, q.key.threadId, q.messageId, q.draft.text, q.payload.toString(), q.switch.orEmpty(), q.folder, q.pull.orEmpty())) data.text(text)
        data.writeInt(q.draft.mentions.size)
        for (m in q.draft.mentions) {
            data.text(m.shown)
            data.text(m.wire)
        }
        data.writeLong(q.createdAt)
    }

    private fun read(data: DataInputStream): QueuedLaunch {
        check(data.readInt() == VERSION)
        val (env, thread, id, text, payload) = List(5) { data.text() }
        val switch = data.text().ifEmpty { null }
        val folder = data.text()
        val pull = data.text().ifEmpty { null }
        val mentions = List(data.readInt().also { check(it in 0..MOST) }) { Mention(data.text(), data.text()) }
        return QueuedLaunch(ThreadKey(env, thread), id, Draft(text, mentions), Json.parseToJsonElement(payload).jsonObject, switch, folder, pull, data.readLong())
    }

    companion object {
        const val PENDING = "pending-task:"
        const val DRAFT = "draft-task:${Drafts.NEW}"
        private const val VERSION = 1
        private const val MOST = 10_000
    }
}
