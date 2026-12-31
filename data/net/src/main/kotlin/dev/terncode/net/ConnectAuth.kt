package dev.terncode.net

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ProvenMachine
import dev.terncode.connect.Secret
import okhttp3.HttpUrl

/** What gets one into a machine on one kind of route. Blocking. */
internal interface MachineAuth {
    /** A token that is good for a while. Throws [NotPaired], or a [ConnectFailure] that may pass. */
    fun token(base: HttpUrl, cancelling: Cancelling): MachineToken

    fun ticket(base: HttpUrl, cancelling: Cancelling): TicketUrl
}

/** The account's way into a machine. Blocking, thread-safe. */
interface ConnectAccess {
    /** [route] is the source that stands in the route: `connect:<account>`. Null when that account is signed out. [isOver]: it is not waited for any more. */
    fun token(route: String, environmentId: String, base: HttpUrl, isOver: () -> Boolean, proven: (HttpUrl) -> ProvenMachine?): ConnectToken?

    /** The machine no longer takes it. */
    fun refused(route: String, environmentId: String, token: ConnectToken)
}

class ConnectToken(val secret: Secret, val expiresAtMillis: Long) {
    override fun toString() = "[token]"
}

/**
 * A machine over T3 Connect. The token comes from the account and goes only to the machine at the address it was made for; it is
 * never on the shelf of pairings, and a pairing's token never goes here.
 */
internal class ConnectAuth(
    private val environmentId: String,
    private val route: String,
    private val engine: NetEngine,
    private val requests: TokenRequests,
    private val access: ConnectAccess,
    /** Addresses where this machine has said who it is, in this connection. */
    private val proven: (HttpUrl) -> ProvenMachine? = { null },
) : MachineAuth {
    override fun token(base: HttpUrl, cancelling: Cancelling): MachineToken = ask(base, cancelling).let(::asMachineToken)

    private fun ask(base: HttpUrl, cancelling: Cancelling): ConnectToken {
        if (cancelling.isCancelled) throw ConnectFailure(TICKET, null, "cancelled")
        return access.token(route, environmentId, base, { cancelling.isCancelled }, proven) ?: throw NotPaired()
    }

    private fun asMachineToken(t: ConnectToken) = MachineToken(t.secret, t.expiresAtMillis / MILLIS, 0, renews = false)

    /** One the machine does not know any more is asked for anew, once. */
    override fun ticket(base: HttpUrl, cancelling: Cancelling): TicketUrl {
        val first = ask(base, cancelling)
        var answer = requests.ticket(base, asMachineToken(first), cancelling)
        val refusal = if (answer.isOk) null else answer.failure(TICKET)
        if (refusal != null && answer.status == TokenRequests.UNAUTHORIZED && refusal.refused && !refusal.isClockProblem) {
            access.refused(route, environmentId, first)
            val second = ask(base, cancelling)
            if (second.secret == first.secret) throw refusal
            answer = requests.ticket(base, asMachineToken(second), cancelling)
        }
        return requests.ticketUrl(engine, environmentId, base, answer)
    }

    private companion object {
        const val TICKET = "socket ticket"
        const val MILLIS = 1_000
    }
}

/** A way in that this build does not have. */
internal object NoAuth : MachineAuth {
    override fun token(base: HttpUrl, cancelling: Cancelling): MachineToken = throw NotPaired()
    override fun ticket(base: HttpUrl, cancelling: Cancelling): TicketUrl = throw NotPaired()
}

/** The socket's address out of a ticket's answer. */
internal fun TokenRequests.ticketUrl(engine: NetEngine, environmentId: String, base: HttpUrl, answer: HttpAnswer): TicketUrl {
    val step = "socket ticket"
    if (!answer.isOk) throw answer.failure(step)
    engine.times.of(environmentId).learn(base, answer.header("date"))
    val ticket = answer.json(step).text("ticket")?.ifEmpty { null } ?: throw ConnectFailure(step, answer.status, "unexpected_answer", "ticket")
    return socketUrl(base, Secret(ticket))
}
