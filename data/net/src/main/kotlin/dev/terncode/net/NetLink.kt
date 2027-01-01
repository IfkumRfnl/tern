package dev.terncode.net

import dev.terncode.calls.Answer
import dev.terncode.calls.MachineSocket
import dev.terncode.calls.RemoteFile
import dev.terncode.calls.SideEvents
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ProvenMachine
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.ProofKey
import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.frame.ServerFrame
import dev.terncode.protocol.json.JsonScan
import dev.terncode.protocol.model.ShellThread
import dev.terncode.protocol.model.TurnItem
import dev.terncode.sync.Cancellable
import dev.terncode.sync.EnvironmentLink
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.HistoryView
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.LinkSocket
import dev.terncode.sync.Machine
import dev.terncode.sync.OlderCursor
import dev.terncode.sync.Route
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SocketTicket
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncClock
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SyncThread
import dev.terncode.sync.SyncTransport
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.thread.ThreadInput
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** The network of one machine: what its session and its sync core ask for. Called on the sync thread, and answers on it. */
class NetLink internal constructor(
    private val environmentId: String,
    private val engine: NetEngine,
    private val sync: SyncThread,
    shelf: TokenShelf,
    key: ProofKey,
    private val clock: SyncClock,
    private val accounts: ConnectAccess? = null,
) : EnvironmentLink, SyncTransport, MachineUploads, SocketCalls, TokenDesk.Listener {
    /** [accounts]: for routes over T3 Connect; without it there are none. */
    constructor(environmentId: String, engine: NetEngine, sync: SyncThread, shelf: TokenShelf, key: ProofKey, accounts: ConnectAccess? = null) :
        this(environmentId, engine, sync, shelf, key, sync, accounts)

    private val requests = TokenRequests(engine, DpopProofs(key, engine.clock))
    private val auth = EnvironmentAuth(environmentId, engine, requests, shelf)
    private val machine = MachineHttp(engine)
    private val door = HeaderDoor(environmentId, engine, requests) { said -> RpcSocket(engine.decode, sync, null, isBeside = { transfers.isNotEmpty() }, said = said) }
    private var base: HttpUrl? = null

    /** Of the route in use. */
    private var inUse: MachineAuth = auth
    private var socket: RpcSocket? = null

    /** The machine's HTTP interface, at the route in use. */
    val http: SyncHttp = Http()

    // Getting in

    /**
     * The first question of a connection, so the one that meets a connection that died in the pocket. After [HEDGE_MILLIS]
     * without an answer it is asked once more over a new one (T3 42b24acdb), and if that is the one that is answered, the old
     * ones are dropped before anything else is asked.
     */
    override fun describe(route: Route, done: (LinkAnswer<Machine>) -> Unit): Cancellable {
        val tries = ArrayList<Cancellable>()
        var waiting = 0
        var isOver = false
        var hedge: Cancellable? = null
        fun end() {
            isOver = true
            hedge?.cancel()
            tries.forEach(Cancellable::cancel)
        }
        fun once(isFresh: Boolean) {
            waiting++
            tries += ask<Machine>({ answer ->
                waiting--
                if (!isOver && (answer is LinkAnswer.Given || waiting == 0)) {
                    end()
                    if (!isFresh || answer !is LinkAnswer.Given) done(answer)
                    else tries += later(done) {
                        engine.dropIdle()
                        answer
                    }
                }
            }) { described(route, isFresh, it) }
        }
        once(isFresh = false)
        hedge = clock.after(HEDGE_MILLIS) { if (!isOver) once(isFresh = true) }
        return Cancellable(::end)
    }

    private fun described(route: Route, isFresh: Boolean, cancelling: Cancelling): Machine {
        val step = "descriptor"
        val answer = machine.send(step, Request.Builder().url(baseOf(route).at(Pairing.DESCRIPTOR)).build(), MachineHttp.SMALL, cancelling, fresh = isFresh)
        if (!answer.isOk) throw answer.failure(step)
        val says = Pairing.descriptor(answer.json(step))
        if (says.environmentId == environmentId) proven[baseOf(route)] = System.nanoTime() to ProvenMachine(says.renewsConnect)
        return says.machine
    }

    /** Where this machine said who it is, and when. A minute is long enough for one connection. */
    private val proven = ConcurrentHashMap<HttpUrl, Pair<Long, ProvenMachine>>()

    private fun provenAt(base: HttpUrl): ProvenMachine? = proven[base]?.takeIf { System.nanoTime() - it.first < PROVEN_NANOS }?.second

    private var paired: () -> Unit = {}

    override fun whenPaired(listener: () -> Unit) {
        paired = listener
        engine.tokens.of(environmentId).listen(this)
    }

    override fun pairedAnew() = onSync { paired() }

    override fun use(route: Route) {
        base = runCatching { baseOf(route) }.getOrNull()
        inUse = authOf(route)
    }

    /** A pairing's token never goes over a route of an account, nor the other way round. */
    private fun authOf(route: Route): MachineAuth {
        if (route.id.startsWith("${KnownRoute.DIRECT}:")) return auth
        val source = KnownRoute.sourceOf(route) ?: return NoAuth
        return accounts?.let { ConnectAuth(environmentId, source, engine, requests, it, ::provenAt) } ?: NoAuth
    }

    override fun authorize(route: Route, done: (LinkAnswer<SocketTicket>) -> Unit): Cancellable {
        val way = authOf(route)
        return ask(done) { door.enter(way, baseOf(route), it) }
    }

    override fun open(route: Route, ticket: SocketTicket, events: SocketEvents): LinkSocket {
        if (ticket is OpenTicket) return ticket.adopt(events).also { socket = it }
        val url = (ticket as TicketUrl).url
        return RpcSocket(engine.decode, sync, events, isBeside = { transfers.isNotEmpty() }).open(engine.socketClient(url), url).also { socket = it }
    }

    private fun baseOf(route: Route): HttpUrl = route.address.toHttpUrlOrNull() ?: throw ConnectFailure("address", null, "host_not_allowed")

    private fun <T> ask(done: (LinkAnswer<T>) -> Unit, work: (Cancelling) -> T): Cancellable = later({ done(it) }) { cancelling ->
        try {
            LinkAnswer.Given(work(cancelling))
        } catch (_: NotPaired) {
            LinkAnswer.Failed(SessionProblem.NotPaired)
        } catch (e: ConnectFailure) {
            dev.terncode.connect.FailureTraces.note(environmentId, e)
            LinkAnswer.Failed(if (e.isApprovalPending) SessionProblem.ApprovalPending else SessionProblem.Unreachable)
        } catch (_: Exception) {
            // Whatever else went wrong, the proof key or the shelf: it did not work this time.
            LinkAnswer.Failed(SessionProblem.Unreachable)
        } catch (_: OutOfMemoryError) {
            LinkAnswer.Failed(SessionProblem.Unreachable)
        }
    }

    /** [work] on a thread that may wait, [done] on the sync thread. */
    private fun <T> later(done: (T) -> Unit, work: (Cancelling) -> T): Cancellable {
        val cancelling = Cancelling()
        engine.io {
            val answer = work(cancelling)
            onSync { if (!cancelling.isCancelled) done(answer) }
        }
        return cancelling
    }

    private fun onSync(task: () -> Unit) {
        try {
            sync.execute { task() }
        } catch (_: RejectedExecutionException) {
            // The machine's thread has ended: nobody waits.
        }
    }

    // The socket

    override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>): Cancellable =
        socket?.stream(Flags.THREAD, Flags.thread(request), ThreadInput::decode, sink) ?: NOTHING

    override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable =
        socket?.stream(Flags.SHELL, Flags.shell(request), ShellInput::decode, sink) ?: NOTHING

    override fun turnItem(threadId: String, itemId: String, done: (TurnItem?) -> Unit) {
        ask(Flags.TURN_ITEM, Flags.turnItem(threadId, itemId), TURN_ITEM_MILLIS, ::item, done)
    }

    override fun olderSettled(before: OlderCursor, limit: Int, done: (List<ShellThread>?) -> Unit) {
        ask(Flags.OLDER_SETTLED, Flags.olderSettled(before, limit), PAGE_MILLIS, { exit -> exit.value?.takeIf { exit.exitTag == "Success" }?.let(DirectDecoder::shellPage) }, done)
    }

    // Anything else

    override fun call(method: String, payload: String, millis: Long, done: (Answer) -> Unit): Cancellable =
        ask(method, payload, millis, Replies::answer) { done(it ?: Answer.None) }

    override fun run(method: String, payload: String, received: (List<JsonElement>, () -> Unit) -> Unit, ended: (Answer) -> Unit): Cancellable? =
        socket?.run(method, payload, Json::parseToJsonElement, received) { ended(Replies.answer(it)) }

    override fun http(path: String, body: HttpBody?, millis: Long, done: (Answer) -> Unit): Cancellable {
        val at = base
        val way = inUse
        return later(done) { cancelling ->
            try {
                if (at == null) Answer.None else answerOf(at, way, path, body, millis, cancelling)
            } catch (_: Exception) {
                Answer.None
            } catch (_: OutOfMemoryError) {
                Answer.None
            }
        }
    }

    override fun open(path: String, query: Map<String, String>, events: SideEvents): MachineSocket? {
        val at = base ?: return null
        val url = at.at(path).newBuilder().apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }.build()
        // It is the only word of a network that is gone without one.
        return SideSocket(events).open(engine.client(url).newBuilder().pingInterval(15, java.util.concurrent.TimeUnit.SECONDS).build(), url)
    }

    override fun stream(path: String, query: Map<String, String>, received: (ByteArray, Int) -> Boolean, done: (Int) -> Unit): Cancellable {
        val at = base
        if (at == null) {
            done(0)
            return NOTHING
        }
        val url = at.newBuilder().encodedPath(at.encodedPath.trimEnd('/') + path).apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }.build()
        val call = engine.client(url).newBuilder().readTimeout(STREAM_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS).callTimeout(0, java.util.concurrent.TimeUnit.MILLISECONDS).build().newCall(Request.Builder().url(url).build())
        Thread({
            val status = try {
                call.execute().use { answer ->
                    if (answer.isSuccessful) {
                        val from = answer.body.byteStream()
                        val bytes = ByteArray(64 * 1024)
                        while (true) {
                            val n = from.read(bytes)
                            if (n < 0 || !received(bytes, n)) break
                        }
                    }
                    answer.code
                }
            } catch (_: Exception) {
                0
            }
            onSync { done(status) }
        }, "tern-stream").apply { isDaemon = true }.start()
        return Cancellable { call.cancel() }
    }

    private fun answerOf(at: HttpUrl, way: MachineAuth, path: String, body: HttpBody?, millis: Long, cancelling: Cancelling): Answer {
        val target = requireNotNull(at.newBuilder().addPathSegments(path.substringBefore('?')).encodedQuery(path.substringAfter('?', "").ifEmpty { null }).build())
        val method = if (body == null) "GET" else "POST"
        val token = way.token(at, cancelling)
        fun signed() = requests.signed(Request.Builder().url(target), method, target, token).header(Flags.PROTOCOL_HEADER, Flags.PROTOCOL)
        val request = signed()
        when (body) {
            null -> request.get()
            is HttpBody.Json -> request.post(body.text.toRequestBody(JSON))
            is HttpBody.Bytes -> {
                body.headers.forEach { (name, value) -> request.header(name, value) }
                request.post(FileBody(body.file, body.type) { })
            }
        }
        // Whoever asks knows how long it may take: a model is loaded, or a recording heard, without a word until it is done.
        val patience = (millis / 1_000).coerceIn(NetEngine.READ_SECONDS, Int.MAX_VALUE.toLong()).toInt()
        val answer = machine.send("http", request.build(), MachineHttp.Limits(millis, MOST_HTTP, MachineHttp.Silence(patience, if (body is HttpBody.Bytes) UPLOAD_SILENCE else NetEngine.READ_SECONDS.toInt())), cancelling) { signed().build() }
        val json = runCatching { Json.parseToJsonElement(answer.body) }.getOrNull()
        if (answer.isOk) return if (answer.body.isBlank()) Answer.Given(JsonNull) else json?.let { Answer.Given(it) } ?: Answer.None
        val error = json as? JsonObject ?: return plainRefusal(answer)
        return Answer.Refused(error.text("message")?.ifEmpty { null } ?: error.text("detail") ?: error.text("_tag") ?: "The machine refused it.", error.text("_tag"), error)
    }

    /** T3's browser stream says why in plain words. What stands before a machine answers for one that is away. */
    private fun plainRefusal(answer: HttpAnswer): Answer {
        if (answer.status in GATEWAY) return Answer.None
        val said = answer.body.trim().takeIf { answer.header("content-type").orEmpty().startsWith("text/plain") && it.length in 1..MOST_SAID }
        return Answer.Refused(said ?: "The machine refused it (${answer.status}).")
    }

    // Uploads

    override fun upload(upload: Upload, progress: (Int) -> Unit, done: (Uploaded) -> Unit): Cancellable {
        val cancelling = Cancelling()
        val at = base
        ask(Flags.CREATE_UPLOAD, Flags.createUpload(upload), SLOT_MILLIS, ::slot) { slot ->
            when {
                slot == null || at == null -> if (!cancelling.isCancelled) done(Uploaded.Failed)
                slot.at == null -> if (!cancelling.isCancelled) done(Uploaded.Refused("Uploads not allowed"))
                cancelling.isCancelled -> release(slot.at.attachmentId)
                else -> transfer(cancelling) {
                    val answer = post(at, slot.at, upload, progress, cancelling)
                    onSync {
                        if (cancelling.isCancelled || answer !is Uploaded.Done) release(slot.at.attachmentId)
                        if (!cancelling.isCancelled) done(answer)
                    }
                }
            }
        }
        return cancelling
    }

    private val transfers = ConcurrentHashMap.newKeySet<Cancelling>()

    /** [work] on a thread for files. */
    private fun transfer(cancelling: Cancelling, work: () -> Unit) {
        transfers += cancelling
        val isTaken = engine.transfer {
            try {
                // Stopped while it waited for its turn.
                if (cancelling !in transfers) cancelling.refuse()
                work()
            } finally {
                transfers -= cancelling
            }
        }
        if (!isTaken) transfers -= cancelling
    }

    override fun stop() {
        for (t in transfers.toList()) {
            transfers -= t
            t.cut()
        }
    }

    /** The address is signed, for this one file: no token goes with it. */
    private fun post(at: HttpUrl, slot: UploadSlot, upload: Upload, progress: (Int) -> Unit, cancelling: Cancelling): Uploaded = try {
        val url = requireNotNull(at.resolve(slot.path))
        val answer = machine.send("upload", Request.Builder().url(url).post(FileBody(upload.file, upload.mime, progress)).build(), MachineHttp.UPLOAD, cancelling)
        if (answer.isOk) Uploaded.Done(slot.attachmentId) else if (answer.status in REFUSALS) Uploaded.Refused(if (answer.status == TOO_LARGE) "Too large" else "Not accepted") else Uploaded.Failed
    } catch (_: ConnectFailure) {
        Uploaded.Failed
    } catch (_: RuntimeException) {
        Uploaded.Failed
    }

    /** Null in it: this session may not upload there, and asking again changes nothing. */
    private class Slotted(val at: UploadSlot?)

    private fun slot(exit: ServerFrame.Exit): Slotted? {
        val value = exit.value?.takeIf { exit.exitTag == "Success" }
            ?: return Slotted(null).takeIf { (Replies.answer(exit) as? Answer.Refused)?.tag == "EnvironmentAuthorizationError" }
        val json = Json.parseToJsonElement(value).jsonObject
        return UploadSlot.of(json.text("attachmentId"), json.text("relativeUrl"))?.let(::Slotted)
    }

    override fun download(attachmentId: String, name: String, into: File, done: (Boolean) -> Unit): Cancellable = asset(Flags.attachment(attachmentId, name), into, done)

    override fun fetch(resource: String, into: File, done: (Boolean) -> Unit): Cancellable = asset("""{"resource":$resource}""", into, done)

    private fun asset(payload: String, into: File, done: (Boolean) -> Unit): Cancellable {
        val cancelling = Cancelling()
        val at = base
        ask(Flags.CREATE_ASSET, payload, PAGE_MILLIS, ::assetPath) { path ->
            // T3's way of saying a project has no favicon: nothing to fetch.
            if (path == null || at == null || cancelling.isCancelled || path.endsWith("/$NO_FAVICON")) done(false)
            else transfer(cancelling) {
                val isThere = fetch(at, path, into, cancelling)
                onSync { done(isThere && !cancelling.isCancelled) }
            }
        }
        return cancelling
    }

    override fun read(resource: String, path: String?, from: Long, done: (FileAnswer) -> Unit): Cancellable {
        val cancelling = Cancelling()
        fun give(answer: FileAnswer) {
            if (!cancelling.isCancelled) done(answer) else if (answer is FileAnswer.Coming) engine.io { answer.part.end() }
        }
        fun ask() {
            ask(Flags.CREATE_ASSET, """{"resource":$resource}""", PAGE_MILLIS, { assetPath(it).orEmpty() }) { said ->
                if (cancelling.isCancelled) Unit
                else if (said == null) give(FileAnswer.Failed)
                else if (said.isEmpty()) give(FileAnswer.Refused)
                else open(said, from, cancelling, ::give)
            }
        }
        // The address is good for an hour, and only for the file as it was.
        if (path == null) ask() else open(path, from, cancelling) { if (it == FileAnswer.Refused && !cancelling.isCancelled) ask() else give(it) }
        return cancelling
    }

    /** The address is signed, for this one file: no token goes with it. It does not take one of the few turns of [transfer], since it may stay open for as long as somebody watches. */
    private fun open(path: String, from: Long, cancelling: Cancelling, done: (FileAnswer) -> Unit) {
        val url = base?.resolve(path)?.takeIf { it.encodedPath.startsWith("/api/assets/") } ?: return done(FileAnswer.Failed)
        transfers += cancelling
        val isTaken = engine.io {
            val answer = try {
                machine.open("asset", url, from, cancelling)?.let { part ->
                    FileAnswer.Coming(path, RemoteFile.Part(part.from, part.total, part.body) {
                        transfers -= cancelling
                        part.end()
                    })
                } ?: FileAnswer.Refused
            } catch (_: ConnectFailure) {
                FileAnswer.Failed
            } catch (_: RuntimeException) {
                FileAnswer.Failed
            }
            if (answer !is FileAnswer.Coming) transfers -= cancelling
            onSync { done(answer) }
        }
        if (!isTaken) {
            transfers -= cancelling
            done(FileAnswer.Failed)
        }
    }

    private fun assetPath(exit: ServerFrame.Exit): String? {
        val value = exit.value?.takeIf { exit.exitTag == "Success" } ?: return null
        return AssetPath.of(Json.parseToJsonElement(value).jsonObject.text("relativeUrl"))
    }

    /** The address is signed, for this one file: no token goes with it. */
    private fun fetch(at: HttpUrl, path: String, into: File, cancelling: Cancelling): Boolean = try {
        val url = requireNotNull(at.resolve(path))
        require(url.encodedPath.startsWith("/api/assets/"))
        machine.download("asset", Request.Builder().url(url).build(), MachineHttp.ASSET, into, cancelling)
    } catch (_: ConnectFailure) {
        false
    } catch (_: RuntimeException) {
        false
    }

    override fun release(attachmentId: String) {
        ask(Flags.DELETE_UPLOAD, Flags.deleteUpload(attachmentId), PAGE_MILLIS, { Unit }) { }
    }

    /** One answer, or null when it failed, was none, or did not come in time. */
    private fun <T : Any> ask(method: String, payload: String, millis: Long, read: (ServerFrame.Exit) -> T?, done: (T?) -> Unit): Cancellable {
        val open = socket ?: return NOTHING.also { onSync { done(null) } }
        var isOver = false
        fun once(answer: T?) {
            if (isOver) return
            isOver = true
            done(answer)
        }
        var asked: Cancellable? = null
        val timer = clock.after(millis) {
            // It is not waited for any longer, and must not be kept as if it were.
            asked?.cancel()
            once(null)
        }
        asked = open.request(method, payload) { exit ->
            timer.cancel()
            engine.decode.execute {
                val answer = runCatching { read(exit) }.getOrNull()
                onSync { once(answer) }
            }
        }
        return Cancellable {
            isOver = true
            timer.cancel()
            asked.cancel()
        }
    }

    private fun item(exit: ServerFrame.Exit): TurnItem? {
        val value = exit.value?.takeIf { exit.exitTag == "Success" } ?: return null
        var found: TurnItem? = null
        JsonScan.forEachField(value, 0) { ks, ke, vs, ve ->
            if (JsonScan.regionEquals(value, ks, ke, "item") && value[vs] == '{') found = DirectDecoder.turnItem(value.substring(vs, ve))
            true
        }
        return found
    }

    // HTTP

    private inner class Http : SyncHttp {
        override fun serverMillis(): Long? = engine.times.of(environmentId).millis()

        override fun thread(threadId: String, done: (ThreadLoad) -> Unit) {
            get("thread", MachineHttp.WINDOW, ThreadLoad.Unavailable, done, { at ->
                at("api/orchestration/threads").addPathSegment(threadId).addPathSegment("bounded")
                    .addQueryParameter("compactTurnItems", "1").addQueryParameter("dedupeBodies", "1").addQueryParameter("compactIds", "1").addQueryParameter("deferWork", "1")
            }) { answer ->
                // Only the machine's own word: a page of something between us is no sign that a thread is gone.
                if (answer.status == NOT_FOUND && answer.failure("thread").refused) ThreadLoad.Missing
                else if (!answer.isOk) ThreadLoad.Unavailable
                else ThreadLoad.Present(ThreadInput.decodeSnapshot(answer.body))
            }
        }

        override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) {
            get("history", MachineHttp.WINDOW, HistoryLoad.Failed(NOT_LOADED), done, { at ->
                at("api/orchestration/threads").addPathSegment(request.threadId).addPathSegment("history").addQueryParameter("cursor", request.cursor).apply {
                    addQueryParameter("compactIds", "1")
                    request.throughEntryId.let { if (it == null) addQueryParameter("deferWork", "1") else addQueryParameter("throughEntryId", it) }
                    view(request.view)?.let { addQueryParameter("view", it) }
                }
            }) { answer -> if (answer.isOk) HistoryLoad.Page(DirectDecoder.historyPage(answer.body)) else HistoryLoad.Failed(NOT_LOADED) }
        }

        private fun view(view: HistoryView): String? = when (view) {
            HistoryView.Full -> null
            HistoryView.Conversation -> "conversation"
            HistoryView.Work -> "work"
        }

        override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable = get("shell", MachineHttp.SHELL, ShellLoad.Failed, done, { at ->
            at("api/orchestration/shell").apply {
                if (request.omitIdleSubagents) addQueryParameter("omitIdleSubagents", "1")
                if (request.omitOlderSettled) addQueryParameter("omitOlderSettled", "1")
                request.resumeFrom?.let { addQueryParameter("resumeFrom", it.toString()) }
            }
        }) { answer ->
            if (!answer.isOk) ShellLoad.Failed else DirectDecoder.shellSnapshot(answer.body)?.let { ShellLoad.Present(it) } ?: ShellLoad.Resumable
        }

        /** [failed] for everything that is not an answer that can be read. */
        private fun <T> get(
            step: String, limits: MachineHttp.Limits, failed: T, done: (T) -> Unit,
            url: ((String) -> HttpUrl.Builder) -> HttpUrl.Builder, read: (HttpAnswer) -> T,
        ): Cancellable {
            val at = base
            val way = inUse
            return later(done) { cancelling ->
                try {
                    if (at == null) failed
                    else {
                        val target = url { path -> at.newBuilder().addPathSegments(path) }.build()
                        val token = way.token(at, cancelling)
                        fun signed() = requests.signed(Request.Builder().url(target), "GET", target, token).header(Flags.PROTOCOL_HEADER, Flags.PROTOCOL).build()
                        val answer = machine.send(step, signed(), limits, cancelling, again = ::signed)
                        if (answer.isOk) engine.times.of(environmentId).learn(target, answer.header("date"))
                        engine.decode.submit<T> { read(answer) }.get()
                    }
                } catch (_: Exception) {
                    failed
                } catch (_: OutOfMemoryError) {
                    failed
                }
            }
        }
    }

    private companion object {
        const val HEDGE_MILLIS = 1_200L
        const val PROVEN_NANOS = 60_000_000_000L
        const val NO_FAVICON = "project-favicon-missing"
        const val TURN_ITEM_MILLIS = 10_000L
        const val STREAM_MILLIS = 20_000L
        const val PAGE_MILLIS = 15_000L
        const val SLOT_MILLIS = 30_000L
        const val NOT_FOUND = 404
        const val MOST_HTTP = 24L shl 20
        val JSON = "application/json".toMediaType()
        const val TOO_LARGE = 413
        val REFUSALS = setOf(400, 409, TOO_LARGE, 415)
        val GATEWAY = 502..504
        const val MOST_SAID = 300
        const val UPLOAD_SILENCE = 60
        const val NOT_LOADED = "Could not load older messages."
        val NOTHING = Cancellable { }
    }
}
