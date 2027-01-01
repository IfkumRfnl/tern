// Renewal at the machine while T3 Connect is out follows T3 Code packages/client-runtime/src/authorization/service.ts
// (issueDpopToken, renewAtHost, expireRejectedToken) at d162d2b47b (MIT, see NOTICE).
package dev.terncode.account

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.JwtPeek
import dev.terncode.connect.MachineClient
import dev.terncode.connect.MachineToken
import dev.terncode.connect.ProvenMachine
import dev.terncode.connect.RelayClient
import dev.terncode.connect.RelayMachine
import dev.terncode.connect.RelayToken
import dev.terncode.connect.RelayTokenStore
import dev.terncode.connect.Secret
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A machine's token of this account, where it is good, and until when it is used. */
class MachineAccess(val token: Secret, val base: HttpUrl, val expiresAtMillis: Long) {
    override fun toString() = "MachineAccess"

    companion object {
        /** With less than this left, the next one is fetched while the app is open anyway ([T3Account.renewAhead]). */
        const val AHEAD = 25 * 60_000L
    }
}

sealed interface SignOut {
    data object Confirmed : SignOut

    /** Gone here. [endByHand]: what may be left at T3, in plain words. */
    data class NotConfirmed(val endByHand: List<String>) : SignOut
}

/**
 * One signed-in account. Thread-safe, off the main thread. A session token lives here and nowhere else, for its minute; the
 * relay's is kept for its half hour and a machine's for its hour, each bound to the key of this phone. What is asked at the
 * same time is asked once. There is one object of each account.
 */
class T3Account internal constructor(val id: String, private val ports: AccountPorts) {
    private val vault = ports.vault

    /** Of the session and its token: held while it is asked for. */
    private val lock = Any()
    private val relay = RelayClient(ports.http, ports.config, ports.proofs, KeptRelayToken(), ports.nowMillis)
    private val tokens = ConcurrentHashMap<String, MachineAccess>()
    private val fetching = HashMap<String, FutureTask<MachineAccess>>()
    private val pauses = ConcurrentHashMap<String, Pause>()

    /** A machine or the relay said no, or not yet: it is not asked again at once. */
    private class Pause(val until: Long, val step: Int, val failure: ConnectFailure)

    @Volatile
    private var isOut = false
    private var session: Pair<Secret, Long>? = null

    private val clerk by lazy {
        val device = vault.read(id, Keys.DEVICE) ?: throw signedOut()
        ports.clerk(device, { vault.read(id, Keys.CLIENT)?.reveal() }, { }) { vault.write(id, Keys.DEVICE, it) }
    }

    /** For the screen only. */
    val email: String? get() = vault.read(id, Keys.EMAIL)?.reveal()

    /** T3 or the user has ended it. */
    val isSignedOut: Boolean get() = isOut

    fun machines(): List<RelayMachine> {
        ports.http.policy.allow(ports.config.relayUrl)
        return renewing("machines") { relay.machines(sessionToken()).usable }
    }

    /** Takes a machine off the account, for everybody. */
    fun unlink(machineId: String) {
        ports.http.policy.allow(ports.config.relayUrl)
        renewing("unlink") { relay.unlink(machineId, sessionToken()) }
    }

    /** [step] once more with a new session token when the relay no longer takes the one that was kept; one that was just issued is not asked for again. */
    private fun <T> renewing(step: String, work: () -> T): T {
        val kept = synchronized(lock) { session }
        return try {
            work()
        } catch (e: ConnectFailure) {
            if (e.step != step || e.reason != "invalid_bearer" || kept == null) throw e
            synchronized(lock) { if (session === kept) session = null }
            work()
        }
    }

    /** One request for each machine, however many ask. [isOver]: the caller does not want it any more, and is let go; the request goes on for the next. */
    /** [proven]: an address whose machine has just said who it is; it is not asked again. */
    fun machineToken(machine: RelayMachine, proven: (HttpUrl) -> ProvenMachine? = { null }, isOver: () -> Boolean = { false }): MachineAccess {
        signedIn()
        kept(machine)?.let { return it }
        pauses[machine.id]?.let { if (it.until > ports.nowMillis()) throw it.failure }
        var mine: FutureTask<MachineAccess>? = null
        val task = synchronized(fetching) {
            fetching[machine.id] ?: good(machine)?.let { return it } ?: FutureTask { fetch(machine, proven) }.also {
                fetching[machine.id] = it
                mine = it
            }
        }
        mine?.let {
            try {
                it.run()
            } finally {
                synchronized(fetching) { fetching.remove(machine.id, it) }
            }
        }
        return join(task, isOver)
    }

    /**
     * The next token while the kept one is good still, so that it is there when the app is opened the next time. Nothing waits
     * for it, and when it fails the kept one stays.
     */
    fun renewAhead(machine: RelayMachine) {
        signedIn()
        val now = kept(machine) ?: return
        if (now.expiresAtMillis - ports.nowMillis() <= MachineAccess.AHEAD) fromRelay(machine, { null }) { }
    }

    private fun join(task: FutureTask<MachineAccess>, isOver: () -> Boolean): MachineAccess {
        while (true) try {
            return task.get(PATIENCE, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            if (isOver()) throw ConnectFailure("connect", null, "cancelled")
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** The user asks: nothing is waited for. */
    fun insist(environmentId: String) {
        pauses.remove(environmentId)
    }

    /**
     * The machine no longer takes [token]. It is not used again, but stays as one that is over: with it the machine is asked
     * for the next while T3 Connect is out. One that came since stays.
     */
    fun forget(environmentId: String, token: Secret) = synchronized(keeping) {
        val old = last(environmentId)
        if (old != null && old.token == token && old.expiresAtMillis > 0) put(environmentId, MachineAccess(old.token, old.base, 0))
        // Signed out meanwhile: nothing outlives that.
        if (isOut) over()
    }

    private fun fetch(machine: RelayMachine, proven: (HttpUrl) -> ProvenMachine?): MachineAccess = try {
        fetchNow(machine, proven).also { pauses.remove(machine.id) }
    } catch (e: ConnectFailure) {
        if (e.isApprovalPending || e.refused) {
            val step = pauses[machine.id]?.let { it.step + 1 } ?: 0
            pauses[machine.id] = Pause(ports.nowMillis() + PAUSES[minOf(step, PAUSES.lastIndex)], step, e)
        }
        throw e
    }

    /** From T3 Connect, or from the machine when T3 Connect gives no answer. */
    private fun fetchNow(machine: RelayMachine, proven: (HttpUrl) -> ProvenMachine?): MachineAccess {
        val approved = last(machine.id)?.takeIf { it.base == machine.httpBase } ?: return fromRelay(machine, proven) { }
        val hasGranted = AtomicBoolean()
        val relay = FutureTask { fromRelay(machine, proven) { hasGranted.set(true) } }
        Thread(relay, "tern-connect").apply { isDaemon = true }.start()
        var hasAsked = false
        try {
            return relay.get(ports.relayPatienceMillis, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            // Once T3 Connect has let the phone in, the rest is up to the machine, however long it takes.
            hasAsked = !hasGranted.get()
            if (hasAsked) atMachine(machine, approved)?.let { return it }
        } catch (_: ExecutionException) {
            // Looked at below.
        }
        try {
            return relay.get()
        } catch (e: ExecutionException) {
            val why = e.cause as? ConnectFailure ?: throw e.cause ?: e
            // An outage that follows a refusal must not bring the earlier approval back.
            if (why.isRelayRefusal) synchronized(keeping) { if (last(machine.id)?.token == approved.token) put(machine.id, null) }
            else if (why.isRelayOutage && !hasAsked) atMachine(machine, approved)?.let { return it }
            signedIn()
            throw why
        }
    }

    /**
     * Only over the tunnel, which is always HTTPS and does not need T3 Connect's own servers. The machine looks for itself
     * whether T3 Connect is out, and lets a phone in for a day at most. Null when it does not.
     */
    private fun atMachine(machine: RelayMachine, approved: MachineAccess): MachineAccess? = try {
        ports.http.policy.allow(approved.base)
        val client = MachineClient(ports.http, ports.proofs, approved.base)
        val isSafe = approved.base.isHttps || ports.config.isLoopback
        val says = if (isSafe) client.descriptor() else null
        val proof = if (says?.id == machine.id && says.renewsConnect) signInProof() else null
        signedIn()
        proof?.let { keep(machine.id, accessOf(client.renewConnect(approved.token, it), approved.base), approved) }
    } catch (_: ConnectFailure) {
        // T3 Connect's outage is what the user can wait out, so that is what is told.
        null
    }

    private fun signInProof(): Secret? = synchronized(lock) { vault.read(id, Keys.SESSION)?.let { clerk.signInProof(it.reveal()) } }

    private fun fromRelay(machine: RelayMachine, proven: (HttpUrl) -> ProvenMachine?, onGrant: () -> Unit): MachineAccess {
        ports.http.policy.allow(ports.config.relayUrl)
        val grant = renewing("exchange") { relay.connect(machine, ports.deviceId, ::sessionToken) }
        onGrant()
        signedIn()
        ports.http.policy.allow(grant.httpBase)
        val client = MachineClient(ports.http, ports.proofs, grant.httpBase)
        // Whoever answers there has to be the machine before it sees the credential.
        val says = proven(grant.httpBase) ?: client.descriptor().let {
            if (it.id != machine.id) throw ConnectFailure("descriptor", null, "unexpected_answer", "other_machine")
            ProvenMachine(it.renewsConnect)
        }
        val signIn = if (says.renewsConnect) vault.read(id, Keys.SESSION)?.reveal() else null
        return checkNotNull(keep(machine.id, accessOf(client.exchange(grant.credential, signIn = signIn), grant.httpBase)))
    }

    private fun accessOf(issued: MachineToken, base: HttpUrl): MachineAccess {
        val lifetime = issued.expiresInSeconds.coerceIn(0, HOUR) * 1000
        return MachineAccess(issued.token, base, ports.nowMillis() + lifetime - minOf(EARLY, lifetime / 4))
    }

    /** Of what is kept of machines, here and in the vault. */
    private val keeping = Any()

    /** [instead]: only in its place. When T3 Connect was heard meanwhile, that counts: null, or the token it gave. */
    private fun keep(machineId: String, access: MachineAccess, instead: MachineAccess? = null): MachineAccess? {
        signedIn()
        val kept = synchronized(keeping) {
            val now = if (instead == null) null else last(machineId)
            if (instead != null && now?.token != instead.token) now?.takeIf { it.expiresAtMillis > ports.nowMillis() }
            else access.also { put(machineId, it) }
        }
        // Signed out meanwhile: what was just written must not outlive that.
        if (isOut) {
            over()
            throw signedOut()
        }
        return kept
    }

    private fun put(machineId: String, access: MachineAccess?) {
        if (access == null) tokens.remove(machineId) else tokens[machineId] = access
        vault.write(id, Keys.machine(machineId), access?.let { Secret("${it.expiresAtMillis} ${it.base} ${it.token.reveal()}") })
    }

    /** Also one that is over. */
    private fun last(machineId: String): MachineAccess? = tokens[machineId] ?: stored(machineId)

    private fun kept(machine: RelayMachine): MachineAccess? {
        if (tokens[machine.id] == null) stored(machine.id)?.let {
            ports.http.policy.allow(it.base)
            tokens.putIfAbsent(machine.id, it)
        }
        return good(machine)
    }

    private fun good(machine: RelayMachine): MachineAccess? = tokens[machine.id]?.takeIf { it.base == machine.httpBase && it.expiresAtMillis > ports.nowMillis() }

    private fun stored(environmentId: String): MachineAccess? {
        val parts = vault.read(id, Keys.machine(environmentId))?.reveal()?.split(' ', limit = 3) ?: return null
        if (parts.size != 3) return null
        return MachineAccess(ports.http.secret(parts[2]), parts[1].toHttpUrlOrNull() ?: return null, parts[0].toLongOrNull() ?: return null)
    }

    /** One for everybody who asks while it is good. */
    private fun sessionToken(): Secret = synchronized(lock) {
        signedIn()
        session?.takeIf { it.second > ports.nowMillis() }?.first?.let { return it }
        val sessionId = vault.read(id, Keys.SESSION) ?: throw signedOut()
        // Every token of the session is for the relay, which is asked next.
        if (ports.opensAhead) ports.http.openAhead(ports.config.relayUrl)
        val token = try {
            clerk.sessionToken(sessionId.reveal())
        } catch (e: ConnectFailure) {
            // T3's own no, by name: it was ended elsewhere. A network's sign-in page is no such word.
            if (!e.refused || e.status != UNAUTHORIZED) throw e
            over()
            throw signedOut()
        }
        val lifetime = (JwtPeek(token).lifetimeSeconds ?: 0).coerceIn(0, HOUR) * 1000
        session = token to ports.nowMillis() + maxOf(0, lifetime - SESSION_EARLY)
        token
    }

    /** Without it a token is fetched anew, so nothing that goes wrong here is anybody's trouble. */
    private inner class KeptRelayToken : RelayTokenStore {
        override fun load(): RelayToken? {
            val parts = try {
                vault.read(id, Keys.RELAY)?.reveal()?.split(' ', limit = 3)
            } catch (_: IOException) {
                null
            }
            val until = parts?.firstOrNull()?.toLongOrNull() ?: return null
            if (parts.size != 3 || parts[1] != ports.proofs.thumbprint || until <= ports.nowMillis()) return null
            return RelayToken(ports.http.secret(parts[2]), RelayClient.SCOPES, (until - ports.nowMillis()) / 1000, until)
        }

        override fun save(token: RelayToken) {
            if (isOut) return
            try {
                vault.write(id, Keys.RELAY, Secret("${token.expiresAtMillis} ${ports.proofs.thumbprint} ${token.token.reveal()}"))
            } catch (_: IOException) {
                // It lives as long as the process.
            }
            // Signed out meanwhile: nothing outlives that.
            if (isOut) over()
        }
    }

    private fun signedIn() {
        if (isOut) throw signedOut()
    }

    private fun signedOut() = ConnectFailure("account", null, "signed_out")

    /** Nothing of it is used from here on, and nothing is left. */
    internal fun over() {
        isOut = true
        tokens.clear()
        vault.erase(id)
    }

    /** T3 first, while there is something to say it with; then everything here, whatever T3 said. */
    fun signOut(): SignOut {
        isOut = true
        val confirmed = synchronized(lock) {
            val sessionId = runCatching { vault.read(id, Keys.SESSION) }.getOrNull()
            session = null
            sessionId != null && endAtT3(sessionId.reveal())
        }
        val isErased = try {
            over()
            true
        } catch (_: IOException) {
            false
        }
        val left = listOfNotNull(
            "This phone's sign-in, in the account page of T3 under devices".takeUnless { confirmed },
            "Tern Code's data on this phone: remove the app's storage in Android's settings".takeUnless { isErased },
        )
        return if (left.isEmpty()) SignOut.Confirmed else SignOut.NotConfirmed(left)
    }

    /** Only what the same client says counts: its session is removed, and is not in its list any more. */
    private fun endAtT3(sessionId: String): Boolean = try {
        clerk.removeSession(sessionId)
        clerk.liveSessions()?.contains(sessionId) == false
    } catch (e: ConnectFailure) {
        false
    } catch (_: IOException) {
        false
    }

    private companion object {
        const val HOUR = 3_600L
        const val EARLY = 300_000L
        const val SESSION_EARLY = 15_000L
        const val PATIENCE = 200L
        const val UNAUTHORIZED = 401

        /** PLAN.md 4.4.7. */
        val PAUSES = listOf(5_000L, 10_000L, 20_000L, 30_000L)
    }
}
