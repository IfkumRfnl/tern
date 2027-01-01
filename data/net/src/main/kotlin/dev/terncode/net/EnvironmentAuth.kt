// Requests from T3 Code packages/client-runtime/src/authorization/remote.ts and connection/onboarding.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.net

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.Secret
import dev.terncode.sync.SocketTicket
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.Request
import okio.Buffer

/** Where the token of a machine is kept, encrypted. A call has happened when it returns. What it throws means: not this time. */
interface TokenShelf {
    fun read(environmentId: String): String?

    fun write(environmentId: String, token: String)

    fun delete(environmentId: String)
}

/** The address of one opening of a socket, with a ticket that works once. Not to be printed. */
internal class TicketUrl(val url: HttpUrl) : SocketTicket {
    override fun toString() = "[ticket]"
}

/** A token bound to our proof key. [renews]: the machine gives a new one for it, also after it expired. */
internal class MachineToken(val secret: Secret, val expiresAt: Long, val lifetime: Long, val renews: Boolean) {
    fun encode(): String = buildJsonObject {
        put("token", secret.reveal())
        put("expiresAt", expiresAt)
        put("lifetime", lifetime)
        put("renews", renews)
    }.toString()

    override fun toString() = "[token]"

    companion object {
        fun decode(text: String): MachineToken? = runCatching {
            val json = Json.parseToJsonElement(text).jsonObject
            MachineToken(Secret(checkNotNull(json.text("token"))), checkNotNull(json.number("expiresAt")), checkNotNull(json.number("lifetime")), json.flag("renews") == true)
        }.getOrNull()
    }
}

/** No token, or one the machine refused by name: only pairing again helps. Nothing is sent with it any more. */
internal class NotPaired : RuntimeException("not paired", null, false, false)

/** The token that was used is not the one on the shelf any more: the machine's word about it says nothing about that one. */
private class Superseded : RuntimeException("paired anew", null, false, false)

/**
 * Who may write to the shelf, for each machine: whoever paired it last (docs/decisions/011.5). One per [NetEngine], which all
 * that pair and all that connect share.
 */
internal class TokenDesk {
    interface Listener {
        fun pairedAnew()
    }

    class Place {
        private val lock = Any()
        private var pairings = 0
        private val listeners = Collections.newSetFromMap(WeakHashMap<Listener, Boolean>())

        /** Nobody else writes or counts meanwhile. [work] gets the number of pairings there were. No network in here. */
        fun <T> holding(work: (pairings: Int) -> T): T = synchronized(lock) { work(pairings) }

        /** Writes the token of a new pairing. Whoever listens hears of it, on this thread. */
        fun paired(write: () -> Unit) {
            val all = synchronized(lock) {
                write()
                pairings++
                listeners.toList()
            }
            all.forEach { it.pairedAnew() }
        }

        /** As long as it lives. */
        fun listen(listener: Listener) {
            synchronized(lock) { listeners += listener }
        }
    }

    private val places = ConcurrentHashMap<String, Place>()

    fun of(environmentId: String): Place = places.getOrPut(environmentId) { Place() }
}

/** Token requests of one machine: blocking, on the engine's threads, with a proof each (RFC 9449). */
internal class TokenRequests(private val engine: NetEngine, private val proofs: DpopProofs) {
    private val http = MachineHttp(engine)

    fun exchange(base: HttpUrl, credential: Secret, renews: Boolean): MachineToken = token("machine token", base, credential, BOOTSTRAP, renews)

    fun renew(base: HttpUrl, current: MachineToken): MachineToken = token("renewal", base, current.secret, ACCESS, true)

    private fun token(step: String, base: HttpUrl, subject: Secret, type: String, renews: Boolean): MachineToken {
        val url = base.at("/oauth/token")
        val answer = proven(step, null) {
            val form = FormBody.Builder()
                .add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
                .add("subject_token", subject.reveal())
                .add("subject_token_type", type)
                .add("requested_token_type", ACCESS)
            if (type == BOOTSTRAP) form.add("client_label", engine.identity.clientLabel).add("client_device_type", "mobile").add("client_os", engine.identity.os)
            Request.Builder().url(url).header("dpop", proofs.create("POST", url).reveal()).post(once(form.build())).build()
        }
        if (!answer.isOk) throw answer.failure(step)
        val json = answer.json(step)
        // A token that is not bound to our key would work for whoever sees it.
        if (json.text("token_type") != "DPoP") throw ConnectFailure(step, answer.status, "unexpected_answer", "token_type")
        val token = json.text("access_token")?.ifEmpty { null } ?: throw ConnectFailure(step, answer.status, "unexpected_answer", "access_token")
        val lifetime = json.number("expires_in") ?: 0
        return MachineToken(Secret(token), engine.clock.epochSeconds(url) + lifetime, lifetime, renews)
    }

    private fun once(form: FormBody): OnceBody = OnceBody(Buffer().also(form::writeTo).readByteArray(), form.contentType())

    fun ticket(base: HttpUrl, token: MachineToken, cancelling: Cancelling?): HttpAnswer {
        val url = base.at("/api/auth/websocket-ticket/rpc")
        // By the socket's kind of connection: the socket that follows takes it over instead of making its own.
        return proven("socket ticket", cancelling, socket = true) { signed(Request.Builder().url(url), "POST", url, token).post(OnceBody(ByteArray(0), null)).build() }
    }

    fun signed(request: Request.Builder, method: String, url: HttpUrl, token: MachineToken): Request.Builder =
        request.header("authorization", "DPoP ${token.secret.reveal()}").header("dpop", proofs.create(method, url, token.secret).reveal())

    /** A ticket of a key-bound session needs the key too: the upgrade carries a proof over the ticket in its query. */
    fun socketUrl(base: HttpUrl, ticket: Secret): TicketUrl {
        val proof = proofs.create("GET", base.at("/ws"), ticket)
        return TicketUrl(socketUrl(base).addQueryParameter("wsTicket", ticket.reveal()).addQueryParameter("dpop", proof.reveal()).build())
    }

    /** Without a way in. */
    fun socketUrl(base: HttpUrl): HttpUrl.Builder = base.at("/ws").newBuilder()
        .addQueryParameter("clientSurface", "mobile")
        .addQueryParameter("clientAppVersion", engine.identity.version)
        .addQueryParameter("clientDeviceType", engine.identity.deviceType)
        .addQueryParameter("clientOs", engine.identity.os)
        .addQueryParameter("orchestrationProtocol", Flags.PROTOCOL)
        .addQueryParameter("clientCapabilities", Flags.CAPABILITIES)
        .addQueryParameter("frameParts", "1")

    /** One repeat, only when the proof's time was refused and the machine's clock is known now: nothing was done the first time. */
    private fun proven(step: String, cancelling: Cancelling?, socket: Boolean = false, request: () -> Request): HttpAnswer {
        val before = request()
        val offset = engine.clock.offsetSeconds(before.url)
        val answer = http.send(step, before, MachineHttp.SMALL, cancelling, socket)
        if (answer.status != UNAUTHORIZED || engine.clock.offsetSeconds(before.url) == offset || !answer.failure(step).isClockProblem) return answer
        return http.send(step, request(), MachineHttp.SMALL, cancelling, socket)
    }

    companion object {
        const val UNAUTHORIZED = 401
        private const val BOOTSTRAP = "urn:t3:params:oauth:token-type:environment-bootstrap"
        private const val ACCESS = "urn:ietf:params:oauth:token-type:access_token"
    }
}

/**
 * The token of one machine over its life. Blocking; one request for a new token at a time. The shelf is written and cleared
 * only while it still holds the token that was used: meanwhile the user can have paired again.
 */
internal class EnvironmentAuth(private val environmentId: String, private val engine: NetEngine, private val requests: TokenRequests, private val shelf: TokenShelf) : MachineAuth {
    /** As it stands on the shelf since pairing number [pairing]. */
    private class Held(val text: String, val token: MachineToken, val pairing: Int)

    private val place = engine.tokens.of(environmentId)

    @Volatile
    private var known: Held? = null

    /** A token that is good for a while. Throws [NotPaired], or a [ConnectFailure] that may pass. */
    override fun token(base: HttpUrl, cancelling: Cancelling): MachineToken = current(base).token

    @Synchronized
    private fun current(base: HttpUrl): Held {
        val held = held()
        val token = held.token
        val left = token.expiresAt - engine.clock.epochSeconds(base)
        return when {
            left > maxOf(MARGIN, token.lifetime / 4) -> held
            !token.renews -> if (left > 0) held else throw NotPaired()
            left > MARGIN -> try {
                renewed(base, held)
            } catch (_: ConnectFailure) {
                held // early, and still good
            }
            else -> renewed(base, held)
        }
    }

    private fun held(): Held = place.holding { pairings ->
        known?.takeIf { it.pairing == pairings } ?: shelf.read(environmentId)?.let { text -> MachineToken.decode(text)?.let { Held(text, it, pairings) } }.also { known = it }
    } ?: throw NotPaired()

    private fun renewed(base: HttpUrl, held: Held): Held {
        val next = try {
            requests.renew(base, held.token)
        } catch (e: ConnectFailure) {
            // Only the machine's own no, by name: a network's sign-in page must not end a pairing.
            if (e.refused && e.status in DENIALS && !e.isApprovalPending && !e.isClockProblem) throw refused(held)
            throw e
        }
        // Kept before it is used. The old one can still be renewed, so a lost answer loses nothing.
        val kept = place.holding { pairings ->
            if (shelf.read(environmentId) != held.text) null
            else next.encode().let { text ->
                shelf.write(environmentId, text)
                Held(text, next, pairings)
            }
        }
        known = kept
        return kept ?: held()
    }

    /** The machine does not know this one any more. */
    private fun refused(held: Held): RuntimeException {
        known = null
        val isOver = place.holding {
            val there = shelf.read(environmentId)
            if (there == held.text) shelf.delete(environmentId)
            there == null || there == held.text
        }
        return if (isOver) NotPaired() else Superseded()
    }

    /** One ticket. A token the machine does not know any more is renewed once; that it cannot be renewed ends the pairing. */
    override fun ticket(base: HttpUrl, cancelling: Cancelling): TicketUrl {
        repeat(PAIRINGS) {
            try {
                return ticketOnce(base, cancelling)
            } catch (_: Superseded) {
                // With the new one.
            }
        }
        throw ConnectFailure(TICKET, null, "unexpected_answer", "pairing")
    }

    private fun ticketOnce(base: HttpUrl, cancelling: Cancelling): TicketUrl {
        val held = current(base)
        var answer = requests.ticket(base, held.token, cancelling)
        val refusal = if (answer.isOk) null else answer.failure(TICKET)
        if (refusal != null && answer.status == TokenRequests.UNAUTHORIZED && refusal.refused && !refusal.isClockProblem) {
            answer = requests.ticket(base, again(base, held), cancelling)
        }
        return requests.ticketUrl(engine, environmentId, base, answer)
    }

    @Synchronized
    private fun again(base: HttpUrl, refused: Held): MachineToken {
        val now = held()
        if (now.token.secret != refused.token.secret) return now.token // renewed or paired by somebody else meanwhile
        return if (now.token.renews) renewed(base, now).token else throw refused(now)
    }

    private companion object {
        const val TICKET = "socket ticket"

        /** Seconds a token must have left to be used for a request. */
        const val MARGIN = 30L
        const val PAIRINGS = 3
        val DENIALS = setOf(400, 401, 403)
    }
}

internal fun HttpUrl.at(path: String): HttpUrl = requireNotNull(resolve(path))
