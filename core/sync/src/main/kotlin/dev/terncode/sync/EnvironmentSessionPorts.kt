package dev.terncode.sync

import dev.terncode.sync.outbox.OutboxCommand
import dev.terncode.sync.outbox.OutboxReply
import dev.terncode.sync.outbox.OutboxStore
import dev.terncode.sync.shell.ShellIdentity

// What an environment session needs from the network. As in Ports.kt: every `done` and every event is called on the sync
// thread, and not from inside the call that asked for it.

/** One way to reach a machine. The link knows what [address] means. Of two that both work, the one with the lower [rank] is worth moving to. */
data class Route(val id: String, val address: String, val rank: Int = 0) {
    /** Who answers there is proven by its name, whatever network the phone is in. */
    internal val isSecure: Boolean get() = address.startsWith("https://", ignoreCase = true)
}

/** What a machine says to anyone who asks. [shell] is null when it does not name its shell flags. */
class Machine(val environmentId: String, val protocol: Int, val shell: ShellIdentity?)

/** The way to one opening of a socket, with the credential in it. It is used once and never printed. */
interface SocketTicket {
    /** It is not used after all. */
    fun discard() = Unit
}

/** Why a machine cannot be used now. The first four are not over by themselves: something has to be done about them. */
enum class SessionProblem { NotPaired, ClientTooOld, ServerTooOld, NoRoute, ApprovalPending, OtherMachine, Unreachable, Lost }

sealed interface LinkAnswer<out T> {
    class Given<T>(val value: T) : LinkAnswer<T>

    class Failed(val problem: SessionProblem) : LinkAnswer<Nothing>
}

/** The server's configuration as far as the sync core reads it. [text] is all of it, as it came. */
/** [serverTime]: the machine's clock when it made the snapshot (T3 `serverTime`), null from an older one. */
class ServerConfig(val environmentId: String, val traits: ServerTraits, val text: String, val serverTime: String? = null)

interface EnvironmentLink {
    fun describe(route: Route, done: (LinkAnswer<Machine>) -> Unit): Cancellable

    /** [SyncHttp] goes this way from now on. */
    fun use(route: Route)

    fun authorize(route: Route, done: (LinkAnswer<SocketTicket>) -> Unit): Cancellable

    /** [listener] is called on the sync thread whenever the machine was paired anew: its token is another one. */
    fun whenPaired(listener: () -> Unit) = Unit

    /** [SyncTransport] uses this socket from now on. One at a time. */
    fun open(route: Route, ticket: SocketTicket, events: SocketEvents): LinkSocket
}

interface SocketEvents {
    fun opened()

    /** By the other end or the network, also before it was open. */
    fun closed()
}

interface LinkSocket {
    /** Grows with every frame that arrived. */
    val frames: Long

    /**
     * Grows with whatever arrives, also with the parts of a message that is not whole yet: on a slow line a large one takes
     * longer than any silence that is allowed, and a line that brings something is alive.
     */
    val received: Long get() = frames

    /** A file goes to the machine or comes from it: on a slow line everything else stands in the queue behind it. */
    val isBesideFile: Boolean get() = false

    fun ping()

    /** The configuration stream; values that are not the first whole configuration are for [EnvironmentSession.Listener]. */
    fun configuration(sink: StreamSink<ConfigurationValue>)

    /** Null: nobody knows whether the server did it. Called at most once, and never after [close]. */
    fun dispatch(command: OutboxCommand, done: (OutboxReply?) -> Unit)

    /** No event of this socket comes after this. */
    fun close()
}

/** One value of the configuration stream; [config] is there when it was a whole configuration. */
class ConfigurationValue(val config: ServerConfig?, val text: String)

class SessionPorts(
    val link: EnvironmentLink,
    val sync: SyncPorts,
    val outbox: OutboxStore,
    val nextId: (prefix: String) -> String,
    /** From 0 to 1, for the jitter of the waits. */
    val random: () -> Double,
    val mark: ConnectMark = ConnectMark.None,
    /** See [OutboxPorts.ready]. */
    val ready: (OutboxCommand) -> String? = { it.payload },
)

/**
 * Says, on the disk, that this machine is being connected: if the process dies meanwhile the next one finds it. Each call has
 * happened when it returns. What it throws is reported, and the connection goes on without.
 */
interface ConnectMark {
    val isSet: Boolean

    fun set()

    fun clear()

    /** Remembers nothing. */
    object None : ConnectMark {
        override val isSet get() = false

        override fun set() = Unit

        override fun clear() = Unit
    }
}
