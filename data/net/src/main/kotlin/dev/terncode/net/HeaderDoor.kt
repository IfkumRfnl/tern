// A socket let in by the headers of its upgrade: T3 Code packages/client-runtime/src/connection/driver.ts
// (openWithHeadersOrTicket) and authorization/remote.ts (resolveDirectDpopWebSocketConnection) at ededc82fb3 (MIT, see NOTICE).
package dev.terncode.net

import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SocketTicket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import okhttp3.HttpUrl
import okhttp3.Request

/** A socket that is open already. It belongs to the session from [adopt] on; one that nobody takes is closed. */
internal class OpenTicket(private val socket: RpcSocket) : SocketTicket {
    private var isTaken = false

    @Synchronized
    fun adopt(events: SocketEvents): RpcSocket {
        isTaken = true
        socket.listen(events)
        return socket
    }

    @Synchronized
    override fun discard() {
        if (!isTaken) socket.close()
    }

    override fun toString() = "[open socket]"
}

/** What the other end said to an upgrade; [status] is null when it said nothing. */
internal class Upgrade(val status: Int?, val date: String?) {
    val isIn get() = status == SWITCHING

    private companion object { const val SWITCHING = 101 }
}

/**
 * The way into a machine: its token and a proof go in the headers of the upgrade itself, so no ticket has to be fetched first,
 * which is one round trip and one signature less. Where that does not work, or takes long, a ticket is asked for as before; that
 * way also renews a token and learns the machine's clock. Unlike T3 tunnels are tried too: one that is gone refuses the upgrade
 * as it would refuse the ticket. Blocking, thread-safe.
 */
internal class HeaderDoor(
    private val environmentId: String,
    private val engine: NetEngine,
    private val requests: TokenRequests,
    private val make: (said: (Upgrade) -> Unit) -> RpcSocket,
) {
    /** Addresses where only the ticket worked, and since when. The reason can pass. */
    private val ticketsOnly = ConcurrentHashMap<HttpUrl, Long>()

    private fun needsTicket(base: HttpUrl): Boolean = ticketsOnly[base]?.let { System.nanoTime() - it < TICKETS_NANOS } == true

    fun enter(way: MachineAuth, base: HttpUrl, cancelling: Cancelling): SocketTicket {
        if (needsTicket(base)) return way.ticket(base, cancelling)
        val url = base.at("/ws")
        val client = engine.socketClient(url)
        val token = way.token(base, cancelling)
        // An upgrade on a connection that is gone would only run into the limit.
        engine.settle()
        if (engine.isQuiet(url)) engine.dropIdle()
        val offset = engine.clock.offsetSeconds(url)
        val signedAt = engine.clock.epochSeconds(url)
        val said = CompletableFuture<Upgrade>()
        val socket = make { said.complete(it) }
        val open = OpenTicket(socket)
        socket.open(client, requests.signed(Request.Builder().url(requests.socketUrl(base).build()), "GET", url, token).build())
        cancelling.onCancel(open::discard)

        fun isIn() = said.isDone && said.get().isIn
        fun entered(): SocketTicket {
            engine.answered(url)
            val date = said.get().date
            engine.clock.learn(url, date)
            engine.times.of(environmentId).run { if (date != null) learn(base, date) else tookProof(signedAt) }
            return open
        }

        val isSlow = try {
            said.get(PATIENCE_MILLIS, TimeUnit.MILLISECONDS)
            false
        } catch (_: TimeoutException) {
            true
        }
        if (isIn()) return entered()
        if (isSlow) {
            // A connection that is gone would not take the ticket either.
            engine.dropIdle()
            // Whichever is first.
            said.thenAccept { if (it.isIn) cancelling.cut() }
        } else engine.clock.learn(url, said.get().date)
        NetTimes.note { "socket headers ${if (isSlow) "slow" else said.get().status ?: "failed"}" }
        val ticket = try {
            way.ticket(base, cancelling)
        } catch (e: Exception) {
            if (isIn()) return entered()
            open.discard()
            throw e
        }
        if (isIn()) return entered()
        open.discard()
        // A token or a clock that had to be put right was the reason, not the headers.
        val isSame = engine.clock.offsetSeconds(url) == offset && runCatching { way.token(base, cancelling).secret == token.secret }.getOrDefault(false)
        if (isSame) ticketsOnly[base] = System.nanoTime()
        return ticket
    }

    private companion object {
        /** T3 `HEADER_SOCKET_PATIENCE`. */
        const val PATIENCE_MILLIS = 1_000L

        /** T3 `TICKET_ADDRESS_TTL_NANOS`. */
        const val TICKETS_NANOS = 3_600_000_000_000L
    }
}
