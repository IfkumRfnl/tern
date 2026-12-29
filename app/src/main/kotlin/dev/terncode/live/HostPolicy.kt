package dev.terncode.live

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.PairingLink
import dev.terncode.net.PlainHttp
import dev.terncode.sync.Cancellable
import dev.terncode.sync.EnvironmentLink
import dev.terncode.sync.LinkAnswer
import dev.terncode.sync.LinkSocket
import dev.terncode.sync.Machine
import dev.terncode.sync.Route
import dev.terncode.sync.SessionProblem
import dev.terncode.sync.SocketEvents
import dev.terncode.sync.SocketTicket
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** An address this build must not speak to. Says nothing about which. */
class HostRefused : RuntimeException("host refused", null, false, false)

/** Where pairing may lead. */
internal interface Hosts {
    fun allows(url: HttpUrl): Boolean

    /** What the user typed: a link, or the code alone. Throws [HostRefused], or [ConnectFailure] for what is neither. */
    fun link(input: String): PairingLink
}

/**
 * Where a build may connect. Debug and bench: the isolated test server on the phone's own loopback, which `adb reverse` leads
 * to the PC, and nowhere else, on any other port neither. Release: the same, until the lead sets `REAL_MACHINES` in
 * app/build.gradle.kts; then whatever tokens may travel to (`PlainHttp`), but never the phone's own loopback.
 * It is asked when a pairing is typed, when a stored route is read and again for every route in use.
 */
internal enum class HostPolicy : Hosts {
    Sandbox {
        override fun allows(url: HttpUrl) = url.scheme == "http" && url.host == "127.0.0.1" && url.port == PORT && url.username.isEmpty() && url.password.isEmpty()
        override val takesCode get() = true
        override val about get() = "This build connects to the test server on 127.0.0.1:4783 only."
    },

    /** The release build before the rule is switched on. */
    Closed {
        override fun allows(url: HttpUrl) = Sandbox.allows(url)
        override val takesCode get() = false
        override val about get() = Sandbox.about
    },
    Real {
        override fun allows(url: HttpUrl) = url.username.isEmpty() && url.password.isEmpty() && !isLoopback(url.host) && !isNumber(url.host) && PlainHttp.allows(url)
        override val takesCode get() = false
        override val about get() = "Paste the whole link: on the machine, T3 Code shows it under its connections, or with \"t3 pair\"."
    },
    ;

    /** A code alone says nothing about the machine: only a build that knows one machine can take it. */
    abstract val takesCode: Boolean

    /** For the pairing screen. */
    abstract val about: String

    fun allows(address: String): Boolean = address.toHttpUrlOrNull()?.let(::allows) == true

    override fun link(input: String): PairingLink {
        val text = input.trim()
        val isCode = CODE.matches(text)
        if (isCode && !takesCode) throw ConnectFailure("pairing link", null, "bad_pairing_link", "code_alone")
        val link = PairingLink.parse(if (isCode) "${ORIGIN}pair#token=$text" else text)
        if (!allows(link.base)) throw HostRefused()
        return link
    }

    companion object {
        const val ORIGIN = "http://127.0.0.1:4783/"
        private const val PORT = 4783
        private val CODE = Regex("[A-Za-z0-9_-]{4,200}")
        private val NUMBER = Regex("0[xX][0-9a-fA-F]*|[0-9]+")

        /** [isSet]: BuildConfig.REAL_MACHINES. No other build than release is ever led to a real machine, whatever is set. */
        fun of(buildType: String, isSet: Boolean): HostPolicy = if (buildType != "release") Sandbox else if (isSet) Real else Closed

        internal fun isLoopback(host: String): Boolean {
            val name = host.lowercase().removeSurrounding("[", "]").trimEnd('.')
            return name == "localhost" || name.endsWith(".localhost") || name.startsWith("127.") || name == "0.0.0.0" || name == "::" ||
                // The loopback of IPv6, and IPv4 addresses written in it, however they are written.
                ':' in name && runCatching { java.net.InetAddress.getByName(name) }.getOrNull().let { it == null || it.isLoopbackAddress || it.isAnyLocalAddress || it is java.net.Inet4Address }
        }

        /** A name that resolvers read as an address (`2130706433`, `0x7f.1`): nobody's machine is called that. */
        internal fun isNumber(host: String): Boolean {
            val parts = host.trimEnd('.').split('.')
            return NUMBER.matches(parts.last()) && !(parts.size == 4 && parts.all { it.length <= 3 && it.toIntOrNull() in 0..255 })
        }
    }
}

/**
 * The last check before anything goes out: no route is asked, entered or opened that the build may not use, or that is not
 * one of the machine's own, as they are stored now. A machine that is switched off has none.
 */
internal class GuardedLink(private val link: EnvironmentLink, private val allows: (Route) -> Boolean) : EnvironmentLink {
    override fun describe(route: Route, done: (LinkAnswer<Machine>) -> Unit): Cancellable = if (allows(route)) link.describe(route, done) else refused()

    override fun use(route: Route) {
        if (!allows(route)) throw HostRefused()
        link.use(route)
    }

    override fun authorize(route: Route, done: (LinkAnswer<SocketTicket>) -> Unit): Cancellable = if (allows(route)) link.authorize(route, done) else refused()

    override fun open(route: Route, ticket: SocketTicket, events: SocketEvents): LinkSocket = if (allows(route)) link.open(route, ticket, events) else refused()

    override fun whenPaired(listener: () -> Unit) = link.whenPaired(listener)

    private fun refused(): Nothing = throw HostRefused()
}

/** Why a machine is not there, in a few words. */
internal fun SessionProblem.words(isOnlyConnect: Boolean = false): String = when (this) {
    SessionProblem.NotPaired -> if (isOnlyConnect) "Sign in to T3 again" else "Pair it again"
    SessionProblem.ClientTooOld -> "Needs a newer Tern Code"
    SessionProblem.ServerTooOld -> "Its T3 Code is too old"
    SessionProblem.NoRoute -> if (isOnlyConnect) "Sign in to T3 again" else "No address this build may use"
    SessionProblem.ApprovalPending -> "Waits for approval on the machine"
    SessionProblem.OtherMachine -> "Another machine answers there"
    SessionProblem.Unreachable, SessionProblem.Lost -> ""
}

/** Why pairing failed. No address, no code, nothing the other end wrote. */
internal fun pairingWords(e: Exception): String = when {
    e is HostRefused -> "This build does not connect to that address."
    e is KeysLost -> "The phone's keys cannot be used."
    e !is ConnectFailure -> "Pairing did not work."
    e.reason == "code_alone" -> "A code alone is not enough. Paste the whole pairing link."
    e.code == "bad_pairing_link" -> "That is not a pairing link or code."
    e.code == "host_not_allowed" -> "This build does not connect to that address."
    e.code == "unsupported_protocol" -> "That machine speaks another version of T3 Code."
    e.code == "other_machine" -> "Another machine answered than the one that was shown. The code was not sent."
    e.refused -> "The machine did not accept the code. It works once, and only for a while."
    else -> "The machine could not be reached."
}
