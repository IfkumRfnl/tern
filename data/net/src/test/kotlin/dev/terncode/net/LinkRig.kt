package dev.terncode.net

import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.LinkSocket
import dev.terncode.sync.Route
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SocketTicket
import dev.terncode.sync.StreamFailure
import dev.terncode.sync.StreamSink
import dev.terncode.sync.SyncClock
import dev.terncode.sync.SyncThread
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** What came out of a stream. */
class Collected<T> : StreamSink<T> {
    val values = CopyOnWriteArrayList<T>()
    val failures = CopyOnWriteArrayList<StreamFailure>()
    val log = CopyOnWriteArrayList<String>()

    override fun received(values: List<T>) {
        log += "values ${values.size}"
        this.values += values
    }

    override fun failed(failure: StreamFailure) {
        log += "failed"
        failures += failure
    }
}

/** A link to a [FakeMachine] that lets everybody in. */
class LinkRig(clockOf: (SyncThread) -> SyncClock = { it }) : AutoCloseable {
    val machine = FakeMachine()
    private val key = SoftwareProofKey.generate()
    val engine = NetEngine(ClientIdentity("TernCode test", "test", "tern-0"), ServerClock())
    val sync = SyncThread({ Thread(it, "sync").apply { isDaemon = true } })
    private val shelf = Shelf().apply { tokens["env-1"] = MachineToken(dev.terncode.connect.Secret("token-1"), System.currentTimeMillis() / 1_000 + 3_600, 3_600, true).encode() }
    val clock = clockOf(sync)
    val link = NetLink("env-1", engine, sync, shelf, key, clock)
    val route = Route("direct:${machine.base}", machine.base)
    val events = CopyOnWriteArrayList<String>()
    var handler: (Asked) -> Told = { Told(404) }

    init {
        machine.handler = { request ->
            when (request.path) {
                "/api/auth/websocket-ticket/rpc" -> Told(200, """{"ticket":"ticket-1"}""")
                else -> handler(request)
            }
        }
    }

    fun <T> on(work: () -> T): T = CompletableFuture<T>().also { f -> sync.execute { runCatching(work).fold(f::complete, f::completeExceptionally) } }.get(20, TimeUnit.SECONDS)

    /** Waits for an answer that comes on the sync thread. */
    fun <T> answer(ask: ((T) -> Unit) -> Unit): T = CompletableFuture<T>().also { f -> sync.execute { ask { sync.check(); f.complete(it) } } }.get(20, TimeUnit.SECONDS)

    fun open(): LinkSocket = opening().also { until("opened") { "opened" in events || "closed" in events } }

    fun ticket(): SocketTicket = (answer<LinkAnswer<SocketTicket>> { link.authorize(route, it) } as LinkAnswer.Given).value

    private fun opening(): LinkSocket {
        val ticket = ticket()
        return on {
            link.use(route)
            link.open(route, ticket, object : SocketEvents {
                override fun opened() { events += "opened" }

                override fun closed() { events += "closed" }
            })
        }
    }

    fun peer(): Peer {
        until("a peer") { machine.peers.isNotEmpty() }
        return machine.peers.last()
    }

    fun until(what: String, test: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!test()) {
            check(System.currentTimeMillis() < end) { "never: $what; events $events" }
            Thread.sleep(2)
        }
    }

    /** Everything that is on its way to the sync thread has arrived. What came is decoded first, which takes long the first time. */
    fun settle() {
        Thread.sleep(150)
        val decode = engine.decode as ThreadPoolExecutor
        until("decoded") { decode.activeCount == 0 && decode.queue.isEmpty() }
        on { }
    }

    override fun close() {
        sync.shutdown()
        engine.close()
        machine.close()
    }
}
