package dev.terncode.net.live

import dev.terncode.connect.DpopProofs
import dev.terncode.connect.PairingLink
import dev.terncode.connect.Secret
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.net.Cancelling
import dev.terncode.net.ClientIdentity
import dev.terncode.net.Commands
import dev.terncode.net.EnvironmentAuth
import dev.terncode.net.KnownRoute
import dev.terncode.net.ModelChoice
import dev.terncode.net.NetEngine
import dev.terncode.net.NetLink
import dev.terncode.net.Pairing
import dev.terncode.net.TokenRequests
import dev.terncode.net.TokenShelf
import dev.terncode.store.CacheStore
import dev.terncode.store.SecretVault
import dev.terncode.store.UserStore
import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.ConfigurationValue
import dev.terncode.sync.ConnectMark
import dev.terncode.sync.EnvironmentSession
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SessionPorts
import dev.terncode.sync.SessionState
import dev.terncode.sync.SessionStatus
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.SyncThread
import dev.terncode.sync.outbox.NewCommand
import dev.terncode.sync.outbox.OutboxRow
import dev.terncode.sync.outbox.OutboxStatus
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.ThreadState
import dev.terncode.sync.thread.ThreadStatus
import java.io.File
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request

/** The isolated server (tools/sandbox). Only this one, and only on loopback. */
object Sandbox {
    const val PORT = 4783
    val isOn: Boolean get() = System.getProperty("tern.sandbox") == "true"
    private val root get() = File(checkNotNull(System.getProperty("tern.root")))

    /** A one-time code; it is not printed. */
    fun pairingCode(): Secret {
        // tern.sandbox.pair: the script that makes a code, where the isolated server is not one of sandbox.ps1.
        val made = System.getProperty("tern.sandbox.pair")?.let { listOf("bash", it) } ?: listOf("pwsh", "-NoProfile", "-File", File(root, "tools/sandbox/sandbox.ps1").path, "pair")
        val process = ProcessBuilder(made).redirectError(ProcessBuilder.Redirect.DISCARD)
        process.environment().keys.removeIf { it.startsWith("T3CODE_") || it.startsWith("CLAUDE") }
        val running = process.start()
        val code = running.inputReader().readText().trim().lines().last()
        check(running.waitFor(60, TimeUnit.SECONDS) && running.exitValue() == 0) { "no pairing code" }
        return Secret(code)
    }

    val model = ModelChoice("ternFake", "tern-fast")

    fun url(port: Int = PORT): HttpUrl = "http://127.0.0.1:$port/".toHttpUrl()
}

/** The whole client of one machine as an app would put it together, in [directory], which survives it. */
class LiveClient(private val directory: File, private val port: Int = Sandbox.PORT, private val isMarked: Boolean = false, private val addresses: List<String> = listOf("http://127.0.0.1:$port/")) : AutoCloseable, EnvironmentSession.Listener {
    val engine = NetEngine(ClientIdentity("TernCode/0.0.1 (JVM test; unofficial third-party client)", "Tern Code test (unofficial)", "tern-0.0.1"))
    val sync = SyncThread({ Thread(it, "tern-sync").apply { isDaemon = true } })
    private val files = JvmStoreFiles(directory)
    val user = UserStore(files.openUser())
    val cache = CacheStore(files, engine.decode, problems = { what, e -> println("store: $what $e") })
    private val vault = SecretVault(user) { STORAGE_KEY }
    private val key = File(directory, "proof-key").let { f -> if (f.exists()) SoftwareProofKey.import(Secret(f.readText())) else SoftwareProofKey.generate().also { f.writeText(it.export().reveal()) } }
    val shelf = object : TokenShelf {
        override fun read(environmentId: String) = vault.get("token:$environmentId")

        override fun write(environmentId: String, token: String) = vault.put("token:$environmentId", token)

        override fun delete(environmentId: String) = vault.delete("token:$environmentId")
    }

    @Volatile
    var shell: ShellState = ShellState.EMPTY
    val told = java.util.concurrent.CopyOnWriteArrayList<SessionStatus>()
    lateinit var environmentId: String
    lateinit var session: EnvironmentSession

    fun pair() {
        val paired = Pairing(engine, shelf, key).pair(PairingLink.parse("http://127.0.0.1:$port/pair#token=${Sandbox.pairingCode().reveal()}"))
        File(directory, "environment").writeText(paired.descriptor.environmentId)
    }

    fun begin(start: Boolean = true): LiveClient {
        environmentId = File(directory, "environment").readText()
        val link = NetLink(environmentId, engine, sync, shelf, key)
        val ports = SessionPorts(link, SyncPorts(link, Paging(link.http), cache.environment(environmentId, sync), sync), Counting(user.outbox(environmentId)), { "$it-${UUID.randomUUID()}" }, Math::random,
            if (isMarked) user.connectMark(environmentId) else ConnectMark.None)
        on {
            session = EnvironmentSession(environmentId, { addresses.map { KnownRoute(it).route } }, ports, { state, _ -> shell = state }, this)
            if (start) session.start()
        }
        return this
    }

    /** Pages of history that came, and whether more was before them. */
    val pages = java.util.concurrent.CopyOnWriteArrayList<Boolean>()

    private inner class Paging(private val http: SyncHttp) : SyncHttp by http {
        override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) = http.history(request) { loaded ->
            if (loaded is HistoryLoad.Page) pages += loaded.page.hasMoreHistory
            done(loaded)
        }

        override fun serverMillis() = http.serverMillis()
    }

    /** How often each command was sent, as the rows say (the twelfth field of the outbox's state: in all its life). */
    val sends = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private inner class Counting(private val stored: OutboxStore) : OutboxStore by stored {
        override fun writeAll(rows: List<OutboxRow>) {
            for (row in rows) sends[row.command.commandId] = row.state.split('\u001f')[11].toInt()
            stored.writeAll(rows)
        }
    }

    override fun changed(status: SessionStatus) {
        told += status
    }

    override fun configuration(value: ConfigurationValue) = Unit

    fun <T> on(work: () -> T): T {
        val answer = CompletableFuture<T>()
        sync.execute {
            try {
                answer.complete(work())
            } catch (e: Throwable) {
                answer.completeExceptionally(e)
            }
        }
        try {
            return answer.get(30, TimeUnit.SECONDS)
        } catch (e: java.util.concurrent.TimeoutException) {
            val stuck = Thread.getAllStackTraces().filterKeys { it.name == "tern-sync" }.values.map { it.take(25).joinToString("\n") }
            throw IllegalStateException("the sync thread does not answer:\n" + stuck.joinToString("\n\n"), e)
        }
    }

    fun until(what: String, millis: Long = 30_000, test: () -> Boolean) {
        val end = System.currentTimeMillis() + millis
        while (!on(test)) {
            check(System.currentTimeMillis() < end) { "not in $millis ms: $what; session ${session.status}, ${told.takeLast(8)}" }
            Thread.sleep(5)
        }
    }

    fun ready() = until("ready") { session.status.state == SessionState.Ready }

    fun live() = until("the shell is live") { shell.status == dev.terncode.sync.shell.ShellStatus.Live }

    /** What a thread shows, for as long as it is open. */
    inner class Shown(val id: String) {
        @Volatile
        var state: ThreadState = ThreadState.EMPTY
        val statuses = java.util.concurrent.CopyOnWriteArrayList<Pair<ThreadStatus, Long>>()

        private val open = on {
            session.sync.openThread(id) { next, _ ->
                state = next
                statuses += next.status to next.sequence
            }
        }

        fun live(): Shown = apply { until("$id is live") { state.status == ThreadStatus.Live } }

        fun close() = on { open.close() }

        fun texts(): List<String> = checkNotNull(state.data).rows.map { "${it.sourceItemId} ${it.item.status}" }
    }

    fun submit(command: NewCommand): String = on { session.sync.submit(command) }

    fun status(commandId: String): OutboxStatus? = on { session.sync.status(commandId) }

    fun isConfirmed(commandId: String): Boolean = on { session.sync.isConfirmed(commandId) }

    fun newThread(title: String): String {
        val project = shell.data!!.projects.first { it.title == "reef" }.id
        val id = "thread-${UUID.randomUUID()}"
        val command = submit(Commands.createThread(id, project, title, Sandbox.model))
        until("$title was made") { session.sync.isConfirmed(command) }
        return id
    }

    fun kick() = on { session.foreground() }

    /** The process ends: nothing is stopped or written, and the files are let go. */
    fun die() {
        sync.shutdown()
        engine.close()
        cache.close()
        user.close()
    }

    override fun close() {
        if (::session.isInitialized) on { session.stop() }
        sync.shutdown()
        engine.close()
        cache.close()
        user.close()
    }

    private companion object {
        val STORAGE_KEY: SecretKey = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    }

    /** What the server holds, asked in another way than the one under test: the whole thread, over HTTP, as plain JSON. */
    inner class Witness {
        private val base = Sandbox.url()
        private val requests = TokenRequests(engine, DpopProofs(key, engine.clock))
        private val auth = EnvironmentAuth(environmentId, engine, requests, shelf)

        fun thread(id: String): JsonObject {
            val url = base.newBuilder().addPathSegments("api/orchestration/threads").addPathSegment(id).build()
            val request = requests.signed(Request.Builder().url(url), "GET", url, auth.token(base, Cancelling())).header("x-t3-orchestration-protocol", "2").build()
            engine.client(url).newCall(request).execute().use { response ->
                check(response.isSuccessful) { "HTTP ${response.code}" }
                return Json.parseToJsonElement(response.body.string()).jsonObject.getValue("projection").jsonObject
            }
        }
    }
}
