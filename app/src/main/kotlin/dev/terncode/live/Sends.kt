package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.trouble
import dev.terncode.feature.composer.model.ModelSelection
import dev.terncode.feature.composer.model.OutgoingMessage
import dev.terncode.feature.composer.model.SendMode
import dev.terncode.feature.composer.model.SendState
import dev.terncode.feature.composer.sync.OutgoingText
import dev.terncode.feature.composer.sync.Payloads
import dev.terncode.feature.composer.sync.SentCommands
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.sync.outbox.CommandTooLong
import dev.terncode.sync.outbox.NewCommand
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * How a message goes out, as it was at the tap: one that is sent again goes the same way. [model] only when the thread's own
 * is known or the user chose one. [compactFirst]: a `/compact` goes before it (T3: threadOutboxDelivery.ts, compactBeforeSend).
 */
internal class SendWith(val model: ModelSelection? = null, val fresh: Boolean = false, val compactFirst: Boolean = false, val context: kotlinx.serialization.json.JsonObject? = null)

/**
 * The messages of one thread between the tap and the outbox. One per thread and process: a screen that is left and opened
 * again finds them. What the outbox could not take is kept on the disk too, until it is sent, taken back or dropped.
 */
internal class Sends(private val backend: Backend, val key: ThreadKey) {
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val draftKey = Drafts.key(key.environmentId, key.threadId)
    private val watchers = CopyOnWriteArrayList<() -> Unit>()

    /** As they were typed, oldest first. */
    private var local: List<OutgoingMessage> = emptyList()

    /** In the outbox, now or before: what is not there any more is done. */
    private val stored = HashSet<String>()

    /** How each of [waiting] was to go, and whose draft its words were. */
    private class Way(val with: SendWith, val from: String) {
        /** Its `/compact` is in the outbox: it does not go a second time. */
        var isCompacted = false
    }

    private val ways = HashMap<String, Way>()

    /** Starts it once more, with the same ids. */
    private var launching: ((OutgoingMessage) -> Unit)? = null

    /** The launches under way, with the hold on the draft's words. */
    private val waits = java.util.concurrent.ConcurrentHashMap<String, Pair<kotlinx.coroutines.Job, Long>>()

    /** The thread is made by the same tap, and that is not in the outbox yet. */
    private var create: NewCommand? = null

    /** It was made here. */
    var isNew = false
        private set

    /** How many times its launch went on under a new thread id: a machine that says "taken" each time is not believed for ever. */
    @Volatile
    private var renames = 0

    /** A screen has shown it. */
    @Volatile
    private var wasSeen = false

    fun observe(changed: () -> Unit): AutoCloseable {
        watchers += changed
        wasSeen = true
        return AutoCloseable {
            watchers -= changed
            if (watchers.isEmpty()) left()
        }
    }

    private fun tell() = watchers.forEach { it() }

    /** Those that the outbox does not have, and never had. */
    val waiting: List<OutgoingMessage> get() = synchronized(lock) { local.filter { it.id !in stored } }

    /** For a screen that has not seen the outbox yet: also those that went into it. */
    val all: List<OutgoingMessage> get() = synchronized(lock) { local }

    fun typed(messageId: String): OutgoingMessage? = synchronized(lock) { local.firstOrNull { it.id == messageId } }

    /** Any thread. [there]: what the outbox has. */
    fun settled(there: Set<String>) = synchronized(lock) {
        val done = stored - there
        stored -= done
        local = local.filter { it.id !in done }
    }

    /** The message is in [waiting] when this returns. The draft goes from the disk only after the outbox has it. */
    fun send(message: OutgoingMessage, with: SendWith) = send(message, Way(with, draftKey))

    private fun send(message: OutgoingMessage, way: Way) {
        synchronized(lock) {
            local = local.filter { it.id != message.id } + message.copy(state = SendState.Sending)
            ways[message.id] = way
        }
        submit(message, way, backend.drafts.hold(way.from, message.draft))
        tell()
    }

    /** The first message of a thread that is made with it. The draft was the new thread's. */
    fun launch(thread: NewCommand, message: OutgoingMessage, from: String = Drafts.NEW, context: kotlinx.serialization.json.JsonObject? = null) {
        synchronized(lock) {
            isNew = true
            create = thread
        }
        send(message, Way(SendWith(context = context), from))
    }

    /**
     * T3's own launch, which the outbox does not know. The words stay in the draft's file until the machine has said that it has
     * them. Asked again after a loss of the connection, with the same ids: it is the same thread then. [switch]: the branch the
     * [folder] has to be on before.
     */
    fun launchOnline(payload: JsonObject, switch: String?, folder: String, message: OutgoingMessage, pull: String? = null) {
        synchronized(lock) {
            isNew = true
            launching = { m -> start(payload, switch, folder, m, backend.drafts.hold(Drafts.NEW, m.draft), pull) }
        }
        start(payload, switch, folder, message, backend.drafts.hold(Drafts.NEW, message.draft), pull)
    }

    /** [pull]: the address of the pull request whose worktree is made first (a `pr` link). [isQueued]: it is on the disk, and may be deleted until it goes. */
    private fun start(payload: JsonObject, switch: String?, folder: String, message: OutgoingMessage, hold: Long, pull: String? = null, isQueued: Boolean = false) {
        synchronized(lock) { local = local.filter { it.id != message.id } + message.copy(state = if (isQueued) SendState.Waiting else SendState.Sending) }
        tell()
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            // A resumed launch already owns its files on disk. A new one must own them before it can wait or go out.
            if (!isQueued && !holdFiles(message, hold, Drafts.NEW)) return@launch
            // T3 B1: a machine that is not there gets it when it is back; meanwhile it is on the disk and listed under Unsent. So is one whose files are on their way.
            if ((!MachineWait.online(backend, key.environmentId) || !backend.attachments.areUp(message.id)) && !waitFor(QueuedLaunch(key, message.id, message.draft, payload, switch, folder, pull, System.currentTimeMillis()), message, hold, isQueued)) return@launch
            if (!goes(message.id)) return@launch backend.drafts.sent(Drafts.NEW, hold)
            val whole = backend.attachments.ready(key.environmentId, message.id, payload.toString())?.let { Json.parseToJsonElement(it) as JsonObject }
            val begun = if (whole == null) Begun.Trouble("Not started: a file could not be sent") else begin(whole, switch, folder, pull)
            // Before the launch is forgotten: a process that dies in between does not give them back to a field.
            if (begun is Begun.Done) backend.attachments.stored(message.id)
            backend.unsent.done(message.id)
            if (begun is Begun.Taken && renames < MOST_RENAMES) return@launch relaunch(payload, switch, folder, message, hold, pull)
            if (begun !is Begun.Done) {
                backend.notice((begun as? Begun.Trouble)?.words ?: "Not started: its thread id is taken")
                return@launch failed(message, hold, Drafts.NEW)
            }
            synchronized(lock) {
                launching = null
                stored += message.id
            }
            backend.drafts.sent(Drafts.NEW, hold)
            backend.drafts.afterwards { backend.words.drop(message.id, WordsFrom.Unsent) }
            tell()
            // The thread has the message by itself from here on.
            delay(SHOWS)
            settled(emptySet())
            backend.attachments.dropped(message.id, key.environmentId)
            tell()
        }
        waits[message.id] = job to hold
        job.invokeOnCompletion { waits.remove(message.id, job to hold) }
        job.start()
    }

    /** Queued, until the machine is back. False: it is not to be sent (the machine was taken off the phone, or it was deleted). */
    private suspend fun waitFor(launch: QueuedLaunch, message: OutgoingMessage, hold: Long, isQueued: Boolean): Boolean {
        synchronized(lock) { local = local.map { if (it.id == message.id) it.copy(state = SendState.Waiting) else it } }
        // The launch's own file holds the words from here on, not the new thread's draft.
        if (isQueued || backend.unsent.queued(launch)) backend.drafts.sent(Drafts.NEW, hold)
        // A discard took over the launch while it was being written. It owns the file until deletion succeeds.
        if (typed(message.id) == null) {
            backend.drafts.sent(Drafts.NEW, hold)
            return false
        }
        tell()
        if (!isReady(message.id)) {
            backend.unsent.done(message.id)
            failed(message, hold, Drafts.NEW)
            return false
        }
        return true
    }

    /** The machine is there and has the files, however long that takes. False: it is not paired any more, or it does not take one of them. */
    private suspend fun isReady(messageId: String): Boolean {
        while (true) {
            if (!MachineWait.until(backend, key.environmentId)) return false
            if (backend.attachments.areUp(messageId)) return true
            if (!backend.attachments.until(messageId)) {
                backend.notice("A file could not be sent")
                return false
            }
        }
    }

    /** From here on it cannot be deleted. False: it was. */
    private fun goes(messageId: String): Boolean {
        synchronized(lock) {
            if (local.none { it.id == messageId }) return false
            local = local.map { if (it.id == messageId) it.copy(state = SendState.Sending) else it }
        }
        backend.unsent.sending(messageId)
        tell()
        return true
    }

    /** A launch that waited when an earlier process ended: it waits again, under the same ids (UnsentDesk). */
    fun resume(launch: QueuedLaunch) {
        val message = OutgoingMessage(launch.messageId, launch.draft, attachments = backend.attachments.of(launch.messageId), state = SendState.Waiting)
        synchronized(lock) {
            isNew = true
            launching = { m -> start(launch.payload, launch.switch, launch.folder, m, backend.drafts.hold(Drafts.NEW, m.draft), launch.pull) }
        }
        // Its own file has the words: the new thread's draft is not to hold them too.
        start(launch.payload, launch.switch, launch.folder, message, NO_HOLD, launch.pull, isQueued = true)
    }

    /** Stop delivery before [UnsentDesk] deletes the task and releases its files. False: already on its way. */
    fun stopWaiting(messageId: String): Boolean {
        synchronized(lock) {
            if (local.none { it.id == messageId && it.state == SendState.Waiting }) return false
            local = local.filter { it.id != messageId }
            launching = null
        }
        waits.remove(messageId)?.let { (job, hold) ->
            job.cancel()
            backend.drafts.sent(Drafts.NEW, hold)
        }
        tell()
        return true
    }

    /**
     * The thread id was another thread's and nothing was made (T3 #49292): the same launch goes under a new id, by the
     * Sends of that thread, and whoever shows this one follows it. The words stay held until the new one holds them.
     */
    private fun relaunch(payload: JsonObject, switch: String?, folder: String, message: OutgoingMessage, hold: Long, pull: String?) {
        val to = ThreadKey(key.environmentId, LaunchIds.newThreadId())
        synchronized(lock) {
            launching = null
            isNew = false
            local = local.filter { it.id != message.id }
        }
        backend.sends(to).also { it.renames = renames + 1 }.launchOnline(LaunchIds.renewed(payload, to.threadId), switch, folder, message, pull)
        backend.drafts.sent(Drafts.NEW, hold)
        Evidence.note("launch_renamed") { mapOf("from" to hashOf(key.threadId), "to" to hashOf(to.threadId)) }
        backend.relaunched(key, to)
        tell()
    }

    /** How a launch went. */
    private sealed interface Begun {
        data object Done : Begun

        /** Its thread id is another's, and nothing was made. */
        data object Taken : Begun

        class Trouble(val words: String) : Begun
    }

    private suspend fun begin(given: JsonObject, switch: String?, folder: String, pull: String?): Begun {
        val calls = backend.calls(key.environmentId)
        if (switch != null) calls.ask("vcs.switchRef", buildJsonObject { put("cwd", folder); put("refName", switch) }).trouble(calls.name)?.let { return Begun.Trouble("Not started: $it") }
        val payload = if (pull == null) given else when (val p = PullStart.prepare(calls, folder, pull)) {
            is PullStart.Prepared.Ready -> Payloads.withWorkspace(given, p.workspace)
            is PullStart.Prepared.Trouble -> return Begun.Trouble(p.words)
        }
        repeat(TRIES) {
            when (val answer = calls.ask("orchestration.launchThread", payload, LAUNCH_MILLIS)) {
                is Answer.Given -> return Begun.Done
                is Answer.Refused -> return if (LaunchIds.taken(answer)) Begun.Taken else Begun.Trouble("Not started: ${answer.words}")
                Answer.None -> delay(AGAIN)
            }
        }
        return Begun.Trouble("${calls.name} did not answer: it may have been started. Look in the inbox before you send it again")
    }

    /** The draft must not regain these files on a restart while the message is queued or in flight. */
    private fun holdFiles(message: OutgoingMessage, hold: Long, from: String): Boolean {
        if (backend.attachments.hold(message.id)) return true
        backend.notice("The message's files could not be saved")
        failed(message, hold, from)
        return false
    }

    private fun submit(message: OutgoingMessage, way: Way, hold: Long) = backend.on(key.environmentId, { failed(message, hold, way.from) }) { machine ->
        val with = way.with
        val command = try {
            if (!holdFiles(message, hold, way.from)) return@on
            synchronized(lock) { create }?.let { machine.submit(it) }
            synchronized(lock) { create = null }
            // Queued both: a compaction that steers a running turn is refused.
            if (with.compactFirst && !way.isCompacted) machine.submit(Payloads.message(key.threadId, OutgoingText("/compact", with.model, SendMode.Queue, idleCompaction = "onReturn")), "${message.id}:compact").also { way.isCompacted = true }
            val mode = if (with.compactFirst) SendMode.Queue else message.mode
            machine.submit(Payloads.message(key.threadId, OutgoingText(message.text, with.model, mode, with.fresh, attachments = message.attachments, context = with.context)), message.id)
        } catch (e: Exception) {
            // Nothing was stored and nothing goes out: the words are still here.
            if (e is CommandTooLong) backend.notice("Too long: ${e.length} characters, and ${e.limit} are the most")
            return@on failed(message, hold, way.from)
        }
        Evidence.note("send_stored") { mapOf("message" to hashOf(message.id), "command" to hashOf(command)) }
        synchronized(lock) {
            stored += message.id
            ways -= message.id
        }
        machine.wanted()
        backend.attachments.stored(message.id)
        backend.drafts.sent(way.from, hold)
        backend.drafts.afterwards { backend.words.drop(message.id, WordsFrom.Unsent) }
        tell()
    }

    /** It stays as a bubble with its words, and on the disk: on this one's way, not on the draft's, which may be another by now. */
    private fun failed(message: OutgoingMessage, hold: Long, from: String) {
        synchronized(lock) { local = local.map { if (it.id == message.id) it.copy(state = SendState.NotSent) else it } }
        backend.drafts.afterwards {
            // Its machine was taken off the phone: nobody is to have the words, and they hold up no draft.
            if (backend.isGone(key.environmentId)) return@afterwards backend.drafts.sent(from, hold)
            val isKept = synchronized(lock) { local.any { it.id == message.id && it.state == SendState.NotSent } } &&
                backend.words.put(KeptWord(message.id, key, if (from == Drafts.NEW) Drafts.NEW else draftKey, message.draft, WordsFrom.Unsent), ifAbsent = true)
            if (isKept) backend.drafts.sent(from, hold)
        }
        tell()
        if (wasSeen && watchers.isEmpty()) left()
    }

    /** Never stored: the same message under the same id, and as it was to go then. */
    fun again(messageId: String): Boolean {
        val message = waiting.firstOrNull { it.id == messageId && it.state == SendState.NotSent } ?: return false
        synchronized(lock) { launching }?.let {
            it(message)
            return true
        }
        send(message, synchronized(lock) { ways[messageId] } ?: Way(SendWith(), draftKey))
        return true
    }

    /** The words of a message that the outbox never had go back to the field. On the sync thread or, without a machine, any. False: it is not one of those. */
    fun takeBack(messageId: String, machine: Machine?): Boolean {
        val message = removed(messageId, machine, dropsThread = false) ?: return false
        if (backend.words.put(KeptWord(messageId, key, draftKey, message.draft, WordsFrom.Unsent), ifAbsent = true)) {
            synchronized(lock) { ways -= messageId }
            backend.words.ready(messageId, draftKey)
            backend.attachments.give(messageId, draftKey, key.environmentId, message.attachments)
        } else {
            synchronized(lock) { local = local + message }
            backend.notice("The words could not be saved")
        }
        tell()
        return true
    }

    fun drop(messageId: String, machine: Machine?): Boolean {
        val message = removed(messageId, machine, dropsThread = true) ?: return false
        backend.words.drop(messageId)
        backend.attachments.dropped(messageId, key.environmentId, message.attachments)
        tell()
        return true
    }

    /** With the thread it would have made, which nothing else waits for. */
    private fun removed(messageId: String, machine: Machine?, dropsThread: Boolean): OutgoingMessage? {
        val message = synchronized(lock) {
            val m = local.firstOrNull { it.id == messageId && it.id !in stored && it.state == SendState.NotSent } ?: return null
            local = local.filter { it.id != messageId }
            // Until the field can take the words the original send options are still needed for Retry.
            if (dropsThread) ways -= messageId
            m
        }
        if (!dropsThread) return message
        synchronized(lock) { create = null }
        val making = machine?.let { SentCommands.creation(it.commands(key.threadId)) }
        if (making != null && making.canDiscard && !making.mayHaveArrived) try {
            machine.discard(making.command.commandId)
        } catch (_: Exception) {
            // An empty thread, then.
        }
        return message
    }

    /** The machine is taken off the phone, with everything that was to go to it. */
    fun forget() {
        scope.cancel()
        synchronized(lock) {
            local = emptyList()
            stored.clear()
            ways.clear()
            create = null
            launching = null
        }
        for ((_, hold) in waits.values) backend.drafts.sent(Drafts.NEW, hold)
        waits.clear()
        tell()
    }

    /** Nobody looks any more. A thread that was never made has no row to come back to: its words are the new thread's again. */
    private fun left() {
        val lost = synchronized(lock) {
            if (create == null && launching == null) return
            local.filter { it.id !in stored && it.state == SendState.NotSent }.also { gone ->
                local = local - gone.toSet()
                ways -= gone.mapTo(HashSet()) { it.id }
            }
        }
        if (lost.isEmpty()) return
        backend.drafts.afterwards {
            for (m in lost) if (backend.words.put(KeptWord(m.id, key, Drafts.NEW, m.draft, WordsFrom.Unsent), ifAbsent = true)) {
                backend.words.ready(m.id, Drafts.NEW)
                backend.attachments.give(m.id, Drafts.NEW, key.environmentId, m.attachments)
            }
        }
    }

    private companion object {
        const val TRIES = 4

        /** No draft has this one (Drafts counts from 1). */
        const val NO_HOLD = 0L
        const val MOST_RENAMES = 2
        const val AGAIN = 3_000L
        const val LAUNCH_MILLIS = 120_000L
        const val SHOWS = 1_500L
    }
}
