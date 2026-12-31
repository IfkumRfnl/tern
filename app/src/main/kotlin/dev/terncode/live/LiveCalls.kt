package dev.terncode.live

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.FileRefused
import dev.terncode.calls.MachineSocket
import dev.terncode.calls.RemoteFile
import dev.terncode.calls.SideEvents
import dev.terncode.calls.Told
import dev.terncode.calls.text
import dev.terncode.calls.value
import dev.terncode.net.FileAnswer
import dev.terncode.net.HttpBody
import dev.terncode.net.SocketCalls
import dev.terncode.sync.Cancellable
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException

/** The questions and streams of the features to one machine. One per machine and process. */
internal class LiveCalls(private val backend: Backend, override val environmentId: String) : MachineCalls, MachineWatcher {
    private val isOnline = MutableStateFlow(false)
    override val online: StateFlow<Boolean> get() = isOnline
    private val said = MutableStateFlow(MachineCalls.NOTHING)
    override val config: StateFlow<JsonObject> get() = said
    override val name: String get() = backend.inbox.environment(environmentId)?.name ?: "The machine"
    private val session = SessionGrants(this)
    override val grants: StateFlow<dev.terncode.calls.Grants> get() = session.grants

    private var attached: Machine? = null

    /** Waited for by questions: they are told when the machine goes. Of the sync thread. */
    private val asking = LinkedHashSet<() -> Unit>()

    /** A ticket for sockets beside the machine's own, good for several of them. */
    private class Media(val ticket: String, val until: Long)

    @Volatile
    private var media: Media? = null

    init {
        backend.on(environmentId, {}, ::attach)
    }

    /** Of the sync thread. Also when the machine comes later than this. */
    fun attach(machine: Machine) {
        if (attached === machine) return
        attached = machine
        machine.watch(this)
        isOnline.value = machine.isOnline
        session.online(machine.isOnline)
        said.value = machine.catalog.whole
    }

    override fun catalog(machine: Machine) {
        said.value = machine.catalog.whole
    }

    override fun status(machine: Machine) {
        isOnline.value = machine.isOnline
        session.online(machine.isOnline)
        if (!machine.isOnline) asking.toList().forEach { it() }
    }

    /** A pull request may be another machine's to answer for, where the user allows it. */
    override suspend fun ask(method: String, payload: JsonObject, millis: Long): Answer =
        if (PullRouting.concerns(method) && backend.pullTrusts.isAnyGiven) backend.pullRouting.ask(RoutedCalls(this, backend), method, payload, millis) else here(method, payload, millis)

    /** To this machine, and no other. */
    suspend fun here(method: String, payload: JsonObject, millis: Long): Answer {
        if (withTimeoutOrNull(WAIT_MILLIS) { isOnline.first { it } } == null) return Answer.None
        session.refusal(method, payload)?.let { return it }
        return suspendCancellableCoroutine { waiting -> backend.on(environmentId, { waiting.give(Answer.None) }) { begin(it, method, payload.toString(), millis, waiting) } }
    }

    private fun begin(machine: Machine, method: String, payload: String, millis: Long, waiting: CancellableContinuation<Answer>) {
        val calls = machine.wires.calls
        if (calls == null || !machine.isOnline || !waiting.isActive) return waiting.give(Answer.None)
        var asked: Cancellable? = null
        lateinit var gone: () -> Unit
        gone = {
            asking -= gone
            asked?.cancel()
            waiting.give(Answer.None)
        }
        asking += gone
        asked = calls.call(method, payload, millis) {
            asking -= gone
            waiting.give(it)
        }
        waiting.invokeOnCancellation { machine.post { gone() } }
    }

    override suspend fun http(path: String, payload: JsonObject?, millis: Long): Answer = over(millis) { calls, done -> calls.http(path, payload?.let { HttpBody.Json(it.toString()) }, millis, done) }

    override suspend fun upload(path: String, file: File, type: String, headers: Map<String, String>, millis: Long): Answer = over(millis) { calls, done -> calls.http(path, HttpBody.Bytes(file, type, headers), millis, done) }

    override suspend fun socket(path: String, query: Map<String, String>, events: SideEvents): MachineSocket? {
        val ticket = ticket() ?: return null
        return suspendCancellableCoroutine { waiting ->
            backend.on(environmentId, { if (waiting.isActive) waiting.resume(null) }) { machine ->
                var wasOpen = false
                val told = object : SideEvents by events {
                    override fun opened() {
                        wasOpen = true
                        events.opened()
                    }

                    override fun closed(code: Int, reason: String, status: Int, headers: Map<String, String>) {
                        // The ticket may be what was refused.
                        if (!wasOpen && status != 0 && status != 404 || code == 1008 || code == 4401) media = null
                        events.closed(code, reason, status, headers)
                    }
                }
                val socket = machine.wires.calls?.open(path, query + ("wsTicket" to ticket), told)
                if (waiting.isActive) waiting.resume(socket) { _, s, _ -> s?.close() } else socket?.close()
            }
        }
    }

    override suspend fun stream(path: String, query: Map<String, String>, millis: Long, received: (ByteArray, Int) -> Boolean): Int {
        val ticket = ticket() ?: return 0
        return withTimeoutOrNull(millis) {
            suspendCancellableCoroutine { waiting ->
                backend.on(environmentId, { if (waiting.isActive) waiting.resume(0) }) { machine ->
                    val calls = machine.wires.calls
                    if (calls == null || !waiting.isActive) {
                        if (waiting.isActive) waiting.resume(0)
                        return@on
                    }
                    val job = calls.stream(path, query + ("wsTicket" to ticket), received) {
                        if (it == 401 || it == 403) media = null
                        if (waiting.isActive) waiting.resume(it)
                    }
                    waiting.invokeOnCancellation { job.cancel() }
                }
            }
        } ?: 0
    }

    private suspend fun ticket(): String? {
        media?.let { if (it.until - System.currentTimeMillis() > MARGIN_MILLIS) return it.ticket }
        val json = http("api/auth/websocket-ticket/media", JsonObject(emptyMap()), WAIT_MILLIS).value ?: return null
        val ticket = json.text("ticket") ?: return null
        val until = json.text("expiresAt")?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() } ?: (System.currentTimeMillis() + 2 * MARGIN_MILLIS)
        media = Media(ticket, until)
        return ticket
    }

    private suspend fun over(millis: Long, send: (SocketCalls, (Answer) -> Unit) -> Cancellable): Answer {
        if (withTimeoutOrNull(WAIT_MILLIS) { isOnline.first { it } } == null) return Answer.None
        return withTimeoutOrNull(millis + WAIT_MILLIS) {
            coroutineScope {
                val answer = async {
                    suspendCancellableCoroutine { waiting ->
                        backend.on(environmentId, { waiting.give(Answer.None) }) { machine ->
                            val calls = machine.wires.calls ?: return@on waiting.give(Answer.None)
                            val job = send(calls) { waiting.give(it) }
                            waiting.invokeOnCancellation { machine.post { job.cancel() } }
                        }
                    }
                }
                // It may take half an hour, but not on a machine that has gone meanwhile.
                val away = async {
                    do isOnline.first { !it } while (withTimeoutOrNull(AWAY_MILLIS) { isOnline.first { it } } != null)
                    Answer.None
                }
                select {
                    answer.onAwait { it }
                    away.onAwait { it }
                }.also {
                    answer.cancel()
                    away.cancel()
                }
            }
        } ?: Answer.None
    }

    override suspend fun fetch(resource: JsonObject, into: File): Boolean {
        if (withTimeoutOrNull(WAIT_MILLIS) { isOnline.first { it } } == null) return false
        return withTimeoutOrNull(FETCH_MILLIS) {
            suspendCancellableCoroutine { waiting ->
                fun give(ok: Boolean) {
                    if (waiting.isActive) waiting.resume(ok)
                }
                backend.on(environmentId, { give(false) }) { machine ->
                    val calls = machine.wires.calls
                    if (calls == null || !machine.isOnline) return@on give(false)
                    val job = calls.fetch(resource.toString(), into) { give(it) }
                    waiting.invokeOnCancellation { machine.post { job.cancel() } }
                }
            }
        } == true
    }

    override fun file(resource: JsonObject): RemoteFile = Remote(resource.toString())

    /**
     * One file, read on a player's thread or on one that writes it down, over whatever way the machine has at that moment. A
     * line that is gone is waited for a while: the phone may just be going from one network to another.
     */
    private inner class Remote(private val resource: String) : RemoteFile {
        private val life = SupervisorJob()

        @Volatile
        private var path: String? = null

        /** What is read now: the one before it has ended. */
        @Volatile
        private var given: RemoteFile.Part? = null

        override fun open(at: Long): RemoteFile.Part = try {
            runBlocking(life) {
                repeat(TRIES) { tried ->
                    if (tried > 0) delay(PAUSE_MILLIS)
                    if (withTimeoutOrNull(WAIT_MILLIS) { isOnline.first { it } } != null) when (val answer = once(at)) {
                        is FileAnswer.Coming -> {
                            path = answer.path
                            given = answer.part
                            return@runBlocking answer.part
                        }
                        FileAnswer.Refused -> throw FileRefused()
                        FileAnswer.Failed -> Unit
                    }
                }
                throw IOException("away")
            }
        } catch (_: CancellationException) {
            given?.end()
            throw IOException("closed")
        }

        private suspend fun once(at: Long): FileAnswer = suspendCancellableCoroutine { waiting ->
            fun give(answer: FileAnswer) {
                if (waiting.isActive) waiting.resume(answer) { _, late, _ -> late.end() } else answer.end()
            }
            backend.on(environmentId, { give(FileAnswer.Failed) }) { machine ->
                val calls = machine.wires.calls
                if (calls == null || !machine.isOnline || !waiting.isActive) return@on give(FileAnswer.Failed)
                var asked: Cancellable? = null
                lateinit var gone: () -> Unit
                gone = {
                    asking -= gone
                    asked?.cancel()
                    give(FileAnswer.Failed)
                }
                asking += gone
                asked = calls.read(resource, path, at) {
                    asking -= gone
                    give(it)
                }
                waiting.invokeOnCancellation { machine.post { gone() } }
            }
        }

        private fun FileAnswer.end() {
            if (this is FileAnswer.Coming) part.end()
        }

        override fun close() {
            life.cancel()
            given?.let { part -> CoroutineScope(Dispatchers.IO).launch { part.end() } }
        }
    }

    private fun CancellableContinuation<Answer>.give(answer: Answer) {
        if (isActive) resume(answer)
    }

    override fun follow(method: String, payload: JsonObject, again: Boolean): Flow<Told> = callbackFlow<Heard> {
        var following: Following? = null
        val watched = if (method == "subscribeVcsStatus") payload.text("cwd") else null
        watched?.let { ClientActivity.Watched.add(environmentId, it) }
        backend.on(environmentId, { over(Told.Lost) }) { machine -> following = Following(machine, method, payload.toString(), again, this).also { it.start() } }
        awaitClose {
            watched?.let { ClientActivity.Watched.remove(environmentId, it) }
            backend.on(environmentId, {}) { following?.stop() }
        }
    }.buffer(Channel.UNLIMITED).transform {
        emit(it.told)
        // Only now may the machine send more of it: whoever reads slowly is not sent more than fits.
        it.taken?.invoke()
    }

    private class Heard(val told: Told, val taken: (() -> Unit)? = null)

    private fun ProducerScope<Heard>.over(last: Told) {
        trySend(Heard(last))
        close()
    }

    /** Of the sync thread. */
    private inner class Following(private val machine: Machine, private val method: String, private val payload: String, private val again: Boolean, private val out: ProducerScope<Heard>) : MachineWatcher {
        private var running: Cancellable? = null
        private var watch: AutoCloseable? = null

        fun start() {
            watch = machine.watch(this)
            if (!machine.isOnline) out.trySend(Heard(Told.Lost))
            status(machine)
        }

        fun stop() {
            watch?.close()
            running?.cancel()
            running = null
        }

        override fun status(machine: Machine) {
            if (!machine.isOnline) lost() else if (running == null && watch != null) begin()
        }

        private fun lost() {
            if (running != null) {
                running = null
                out.trySend(Heard(Told.Lost))
            }
            if (!again) end()
        }

        private fun begin() {
            out.trySend(Heard(Told.Began))
            running = machine.wires.calls?.run(method, payload, { values, taken ->
                values.forEachIndexed { n, v -> out.trySend(Heard(Told.Value(v), if (n == values.lastIndex) taken else null)) }
                if (values.isEmpty()) taken()
            }) { answer ->
                running = null
                val last = when (answer) {
                    is Answer.Given -> Told.Ended
                    is Answer.Refused -> Told.Refused(answer.words, answer.tag, answer.error)
                    Answer.None -> Told.Lost
                }
                out.trySend(Heard(last))
                end()
            } ?: return out.trySend(Heard(Told.Lost)).let { end() }
        }

        private fun end() {
            watch?.close()
            watch = null
            out.close()
        }
    }

    private companion object {
        const val MARGIN_MILLIS = 30_000L
        const val WAIT_MILLIS = 8_000L

        /** Whoever has been gone for so long does not answer what was asked before. */
        const val AWAY_MILLIS = 20_000L

        /** Past the longest a small file may take ([SocketCalls.fetch]), which gives up by itself. */
        const val FETCH_MILLIS = 660_000L

        /** For a file that is read as it comes. */
        const val TRIES = 3
        const val PAUSE_MILLIS = 500L
    }
}
