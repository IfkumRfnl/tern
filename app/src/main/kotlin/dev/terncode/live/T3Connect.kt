package dev.terncode.live

import dev.terncode.account.Accounts
import dev.terncode.account.MachineAccess
import dev.terncode.account.SignOut
import dev.terncode.account.T3Account
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ProvenMachine
import dev.terncode.connect.RelayMachine
import dev.terncode.net.ConnectAccess
import dev.terncode.net.ConnectToken
import dev.terncode.net.KnownRoute
import dev.terncode.net.RouteKind
import dev.terncode.net.Routes
import dev.terncode.store.EnvironmentRecord
import dev.terncode.store.UserStore
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What T3 Connect needs of the backend. [changed]: the machine's record is stored. [marks]: which machines the user took off.
 * [whileOpen]: after so many milliseconds, if the app is open then.
 */
internal class ConnectPorts(
    val accounts: () -> Accounts,
    val user: () -> UserStore,
    val changed: (EnvironmentRecord) -> Unit,
    val marks: MachineMarks,
    val whileOpen: (Long, () -> Unit) -> Unit = { _, _ -> },
)

/** The accounts of the phone and the machines that are reached through them. Blocking, thread-safe. */
internal class T3Connect(private val ports: ConnectPorts) : ConnectAccess {
    private val made = lazy { ports.accounts() }
    private val accounts by made

    fun signedIn(): List<T3Account> = accounts.all()

    fun flow() = accounts.flow()

    override fun token(route: String, environmentId: String, base: HttpUrl, isOver: () -> Boolean, proven: (HttpUrl) -> ProvenMachine?): ConnectToken? {
        val account = accountOf(route) ?: return null
        val home = homeOf(route, environmentId, base) ?: return null
        val access = try {
            account.machineToken(RelayMachine(environmentId, "", "", home), proven, isOver)
        } catch (e: ConnectFailure) {
            if (account.isSignedOut) return null
            throw e
        }
        if (access.base != home) {
            // T3 moved the machine's address. The next attempt goes there.
            move(environmentId, route, access.base)
            throw ConnectFailure("connect", null, "moved")
        }
        val left = access.expiresAtMillis - System.currentTimeMillis()
        if (renewals.put("$route $environmentId", access.expiresAtMillis) != access.expiresAtMillis) {
            // A machine ends the connection with its token's hour: the next token is there by then.
            ports.whileOpen(maxOf(0, left) + 1_000) { renew(route, environmentId, home) }
            if (left > MachineAccess.AHEAD) ports.whileOpen(left - MachineAccess.AHEAD) { renewAhead(route, environmentId, home) }
        }
        // The app was closed when that was due, or it failed.
        if (left <= MachineAccess.AHEAD && isDue("$route $environmentId")) ports.whileOpen(SOON) { renewAhead(route, environmentId, home) }
        return ConnectToken(access.token, access.expiresAtMillis)
    }

    private val homes = ConcurrentHashMap<String, HttpUrl>()

    /**
     * Where T3 has the machine: its token is asked for there, also when the phone goes to an address in the machine's own
     * network, which T3 knows nothing of. The machine takes the token at each of its addresses. Asked at every request.
     */
    private fun homeOf(route: String, environmentId: String, base: HttpUrl): HttpUrl? {
        if (!RouteKind.of(base).isNearby) return base
        return homes["$route $environmentId"] ?: ports.user().environments().firstOrNull { it.id == environmentId }?.let(::routes).orEmpty()
            .firstOrNull { it.source == route }?.address?.toHttpUrlOrNull()?.also { homes["$route $environmentId"] = it }
    }

    /** By route and machine, until when the token is used. */
    private val renewals = ConcurrentHashMap<String, Long>()

    private val triedAhead = ConcurrentHashMap<String, Long>()

    /** Every request asks: the next token is not tried for at each. */
    private fun isDue(key: String): Boolean {
        val now = System.currentTimeMillis()
        val before = triedAhead[key]
        if (before != null && now - before in 0..TRY_AHEAD) return false
        return if (before == null) triedAhead.putIfAbsent(key, now) == null else triedAhead.replace(key, before, now)
    }

    /** A token is renewed halfway through its hour, so that whoever opens the app again soon finds one that is good. */
    private fun renewAhead(route: String, environmentId: String, base: HttpUrl) {
        if (!isOn(route, environmentId)) return
        try {
            accountOf(route)?.renewAhead(RelayMachine(environmentId, "", "", base))
        } catch (_: ConnectFailure) {
            return
        }
        renew(route, environmentId, base)
    }

    private fun isOn(route: String, environmentId: String) =
        ports.user().environments().any { it.id == environmentId && it.isEnabled && routes(it).any { r -> r.source == route } }

    private fun renew(route: String, environmentId: String, base: HttpUrl) {
        if (!isOn(route, environmentId)) return
        try {
            token(route, environmentId, base, { false }) { null }
        } catch (_: ConnectFailure) {
            // The next connection asks for one.
        }
    }

    override fun refused(route: String, environmentId: String, token: ConnectToken) {
        accountOf(route)?.forget(environmentId, token.secret)
    }

    /** The user asks for this machine: it is not waited any longer. */
    fun insist(environmentId: String) {
        if (made.isInitialized()) accounts.known().forEach { it.insist(environmentId) }
    }

    private fun accountOf(route: String): T3Account? = signedIn().firstOrNull { source(it) == route }

    /** What T3 lists now; machines of this phone that moved are told, and those it does not have yet are put on it. */
    fun machines(account: T3Account): List<RelayMachine> {
        val generation = signOuts.get()
        val listed = account.machines()
        for (m in listed) move(m.id, source(account), m.httpBase)
        adopt(account, listed, generation)
        return listed
    }

    /** Every account of the phone is asked what it has: when the app starts, as T3 does. */
    fun listAll() {
        for (account in signedIn()) try {
            machines(account)
        } catch (_: ConnectFailure) {
            // The next listing does it.
        }
    }

    /** Sign-outs so far: a listing that began before one puts nothing on the phone (T3 `relayGeneration`). */
    private val signOuts = AtomicInteger()
    private val adopting = Any()

    private fun adopt(account: T3Account, listed: List<RelayMachine>, generation: Int) {
        synchronized(adopting) {
            if (generation != signOuts.get() || account.isSignedOut) return
            for (m in adopted(listed, ports.user().environments(), ports.marks.removed(), signedInSources())) add(account, m, byHand = false)
        }
    }

    private val lookedAt = AtomicLong()

    /** A machine does not answer where it was: perhaps T3 knows another address. Not often. */
    fun lookAgain(now: Long = System.currentTimeMillis()) {
        val before = lookedAt.get()
        if (now - before < LOOK_AGAIN || !lookedAt.compareAndSet(before, now)) return
        for (account in signedIn()) try {
            machines(account)
        } catch (_: ConnectFailure) {
            // Nobody was asked, so it is not long until the next time.
            lookedAt.set(now - LOOK_AGAIN + LOOK_SOON)
        }
    }

    fun has(account: T3Account, environmentId: String): Boolean =
        ports.user().environments().any { it.id == environmentId && it.isEnabled && routes(it).any { r -> r.source == source(account) } }

    private fun signedInSources(): Set<String> = signedIn().mapTo(HashSet(), ::source)

    /** [byHand]: the user asked for it, so a machine they took off once is theirs again, and one they switched off is on. */
    fun add(account: T3Account, machine: RelayMachine, byHand: Boolean = true) {
        if (byHand) ports.marks.added(machine.id)
        val live = signedInSources()
        val mine = source(account)
        change(machine.id) { known, count ->
            // Those of accounts that are gone have no use any more.
            val others = known?.let(::routes).orEmpty().filter { it.source != mine && !isOver(it, live) }
            val routes = Routes.encode(others + KnownRoute(machine.httpBase.toString(), mine))
            val now = System.currentTimeMillis()
            known?.copy(routesJson = routes, isEnabled = byHand || !MachineSwitch.isOff(known), updatedAt = now) ?: EnvironmentRecord(machine.id, PairingDesk.shown(machine.label), routes, count.toLong(), true, updatedAt = now)
        }
    }

    /**
     * Only what came by the account goes: first its routes, so that nothing is asked of it any more. A machine
     * that is left without a way stays listed while it has messages that were not delivered.
     */
    fun signOut(account: T3Account): SignOut = synchronized(adopting) {
        // A listing still under way no longer puts anything on the phone, and the next sign-in adds what was taken off.
        signOuts.incrementAndGet()
        ports.marks.forgetRemoved()
        val store = ports.user()
        for (id in store.environments().map { it.id }) change(id) { known, _ ->
            val left = known?.let(::routes).orEmpty().filter { it.source != source(account) }
            if (known == null || left.size == routes(known).size) return@change null
            known.copy(routesJson = Routes.encode(left), isEnabled = known.isEnabled && (left.isNotEmpty() || store.outbox(id).keys().isNotEmpty()))
        }
        account.signOut()
    }

    /** The phone's keys are new: nothing that was kept can be opened. */
    fun keysAreNew() {
        if (made.isInitialized()) try {
            accounts.forget()
        } catch (_: IOException) {
            // Whoever has the store erases it.
        }
    }

    private fun move(environmentId: String, source: String, to: HttpUrl) = change(environmentId) { known, _ ->
        if (known == null || !known.isEnabled || routes(known).none { it.source == source && it.address != to.toString() }) null
        else known.copy(routesJson = Routes.encode(routes(known).filter { it.source != source } + KnownRoute(to.toString(), source)))
    }

    private fun change(id: String, next: (EnvironmentRecord?, Int) -> EnvironmentRecord?) {
        ports.user().changeEnvironment(id, next)?.let {
            homes.clear()
            ports.changed(it)
        }
    }

    private fun routes(record: EnvironmentRecord) = Routes.decode(record.routesJson)

    private fun source(account: T3Account) = "connect:${account.id}"

    companion object {
        private const val LOOK_AGAIN = 300_000L
        private const val TRY_AHEAD = 300_000L

        /** Out of the way of a start. */
        private const val SOON = 10_000L
        private const val LOOK_SOON = 30_000L

        /**
         * T3 `adoptDiscoveredEnvironments` (6ae7dc614): what the account lists is put on the phone, unless the phone has it
         * over some way already (it gets no T3 Connect route then) or the user took it off here. A record with no way
         * left is what a sign-out left of it, and one with the route of a sign-in that T3 ended waits for the next one
         * ([live]: the sources of those there are): both take the account's route again.
         */
        fun adopted(listed: List<RelayMachine>, records: List<EnvironmentRecord>, removed: Set<String>, live: Set<String>): List<RelayMachine> {
            val saved = records.filter { r -> Routes.decode(r.routesJson).let { ways -> ways.isNotEmpty() && ways.none { isOver(it, live) } } }.mapTo(HashSet()) { it.id }
            return listed.filter { it.id !in saved && it.id !in removed }.distinctBy { it.id }
        }

        /** Every sign-in has its own id: the route of one that is over leads nowhere any more. */
        private fun isOver(route: KnownRoute, live: Set<String>) = route.source != KnownRoute.DIRECT && route.source !in live
    }
}
