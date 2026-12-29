package dev.terncode.store

import dev.terncode.protocol.decode.direct.DirectDecoder
import dev.terncode.protocol.model.ShellSnapshot
import dev.terncode.store.jvm.JvmStoreFiles
import dev.terncode.sync.Cancellable
import dev.terncode.sync.HistoryLoad
import dev.terncode.sync.HistoryRequest
import dev.terncode.sync.ShellLoad
import dev.terncode.sync.ShellRequest
import dev.terncode.sync.ShellSubscription
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncClock
import dev.terncode.sync.SyncHttp
import dev.terncode.sync.SyncPorts
import dev.terncode.sync.SyncStore
import dev.terncode.sync.SyncTransport
import dev.terncode.sync.ThreadLoad
import dev.terncode.sync.ThreadSubscription
import dev.terncode.sync.shell.CachedShell
import dev.terncode.sync.shell.ShellIdentity
import dev.terncode.sync.shell.ShellInput
import dev.terncode.sync.shell.ShellSession
import dev.terncode.sync.shell.ShellState
import dev.terncode.sync.thread.CachedThread
import dev.terncode.sync.thread.ThreadInput
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Synthetic values in the form of the wire. */
object Wire {
    fun thread(n: Int, title: String = "T$n", settled: Boolean = false, pad: Int = 0) =
        """{"id":"thread-$n","projectId":"p-${n % 3}","title":"$title","status":"completed","providerInstanceId":"fake","updatedAt":"2026-06-20T00:${"%02d".format(n % 60)}:00.000Z",""" +
            """"latestUserMessageAt":"2026-06-20T00:${"%02d".format(n % 60)}:00.000Z","pinnedAt":null,"lineage":{"parentThreadId":${if (n % 10 == 0) "\"thread-1\"" else "null"}}""" +
            (if (settled) ""","settledAt":"2026-06-20T00:00:00.000Z"""" else "") + (if (pad > 0) ""","pullRequests":[{"note":"${"y".repeat(pad)}"}]""" else "") + "}"

    fun project(n: Int) = """{"id":"p-$n","title":"Project $n","workspaceRoot":"/p$n","repositoryIdentity":{"root":"r$n"}}"""

    fun shell(threads: List<String>, sequence: Long = 100, projects: List<String> = (0..2).map(::project)) =
        """{"schemaVersion":2,"snapshotSequence":$sequence,"threads":[${threads.joinToString(",")}],"archivedThreads":[],"projects":[${projects.joinToString(",")}],"olderSettled":{"count":4}}"""

    fun snapshotItem(shell: String) = """{"kind":"snapshot","snapshot":$shell}"""

    fun updated(sequence: Long, thread: String) = """{"kind":"thread.updated","sequence":$sequence,"location":"active","thread":$thread}"""

    fun removed(sequence: Long, id: String) = """{"kind":"thread.removed","sequence":$sequence,"location":"active","threadId":"$id"}"""

    private fun item(n: Int, text: String) =
        """{"id":"item-$n","threadId":"t","runId":"run-1","nodeId":null,"providerThreadId":null,"providerTurnId":null,"nativeItemRef":null,"parentItemId":null,""" +
            """"ordinal":$n,"status":"completed","title":null,"startedAt":null,"completedAt":null,"updatedAt":"2026-06-20T00:00:00.000Z","type":"assistant_message","messageId":"message-$n","text":"$text","streaming":false}"""

    /** A window as it is cached. */
    fun window(threadId: String, sequence: Long, items: Int, text: (Int) -> String = { "Text $it" }): String {
        val all = (1..items).map { item(it, text(it)) }
        val rows = all.mapIndexed { i, item -> """{"position":$i,"visibility":"local","sourceThreadId":"$threadId","sourceItemId":"item-${i + 1}","item":$item}""" }
        return """{"snapshotSequence":$sequence,"projection":{"thread":{"id":"$threadId","projectId":"p-1","title":"Title","updatedAt":"2026-06-20T00:00:00.000Z"},"runs":[],"messages":[],""" +
            """"turnItems":[${all.joinToString(",")}],"visibleTurnItems":[${rows.joinToString(",")}],"updatedAt":"2026-06-20T00:00:00.000Z"},"historyCursor":"cursor-1","hasMoreHistory":true}"""
    }

    fun cached(threadId: String, sequence: Long, items: Int = 3, text: (Int) -> String = { "Text $it" }): CachedThread = CachedThread.decode(window(threadId, sequence, items, text))
}

/** A real shell session that writes to a real store; its stream is fed by the test. */
class ShellRig(store: SyncStore, val identity: ShellIdentity? = IDENTITY, now: () -> Long = { 1_000L }) : SyncTransport, SyncHttp {
    private val sinks = ArrayList<StreamSink<ShellInput>>()
    val subscriptions = ArrayList<ShellSubscription>()
    var state: ShellState = ShellState.EMPTY
    val session = ShellSession(
        SyncPorts(this, this, store, object : SyncClock {
            override fun nowMillis() = now()

            override fun after(delayMillis: Long, task: () -> Unit) = Cancellable { }
        }),
    ) { state, _ -> this.state = state }

    fun receive(vararg values: String) = sinks.last().received(values.map(ShellInput::decode))

    override fun subscribeShell(request: ShellSubscription, sink: StreamSink<ShellInput>): Cancellable {
        subscriptions += request
        sinks += sink
        return Cancellable { }
    }

    override fun subscribeThread(request: ThreadSubscription, sink: StreamSink<ThreadInput>) = Cancellable { }

    override fun turnItem(threadId: String, itemId: String, done: (dev.terncode.protocol.model.TurnItem?) -> Unit) = done(null)

    override fun thread(threadId: String, done: (ThreadLoad) -> Unit) = done(ThreadLoad.Unavailable)

    override fun history(request: HistoryRequest, done: (HistoryLoad) -> Unit) = done(HistoryLoad.Failed("no"))

    override fun shell(request: ShellRequest, done: (ShellLoad) -> Unit): Cancellable {
        done(ShellLoad.Failed)
        return Cancellable { }
    }

    companion object {
        val IDENTITY = ShellIdentity("1.0.0", "42", omitIdleSubagents = true, omitOlderSettled = false)

        fun snapshot(text: String): ShellSnapshot = checkNotNull(DirectDecoder.shellSnapshot(text))
    }
}

val DIRECT = Executor { it.run() }

fun SyncStore.save(thread: CachedThread) = saveThread(thread, dev.terncode.sync.thread.ThreadChange.EVERYTHING)

fun <T> answer(ask: ((T) -> Unit) -> Unit): T = CompletableFuture<T>().also { f -> ask { f.complete(it) } }.get(20, TimeUnit.SECONDS)

/** Everything a test of the cache needs; problems are collected. */
class CacheRig(val files: JvmStoreFiles, rules: InboxRules = PlainInboxRules, now: () -> Long = { 5_000L }) : AutoCloseable {
    val problems = java.util.concurrent.CopyOnWriteArrayList<String>()
    val store = CacheStore(files, DIRECT, rules, { what, e -> problems += "$what: $e" }, now)
    private val environments = HashMap<String, SyncStore>()

    fun env(id: String = "e"): SyncStore = environments.getOrPut(id) { store.environment(id, DIRECT) }

    fun shell(id: String = "e"): CachedShell? = answer { env(id).loadShell(it) }

    fun thread(threadId: String, id: String = "e"): CachedThread? = answer { env(id).loadThread(threadId, it) }

    /** A session over this store that has loaded what there is. */
    fun session(id: String = "e", identity: ShellIdentity? = ShellRig.IDENTITY): ShellRig = ShellRig(env(id), identity).also {
        it.session.open()
        shell(id) // the reader has one thread: after this the session has its answer
        store.flush()
        it.session.connected(it.identity)
    }

    override fun close() = store.close()
}
