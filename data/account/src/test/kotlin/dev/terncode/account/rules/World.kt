package dev.terncode.account.rules

import dev.terncode.account.AccountPorts
import dev.terncode.account.AccountVault
import dev.terncode.account.Accounts
import dev.terncode.account.SignInFlow
import dev.terncode.account.SignInFlow.Step
import dev.terncode.account.T3Account
import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ConnectHttp
import dev.terncode.connect.ConnectIdentity
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.HostPolicy
import dev.terncode.connect.RelayMachine
import dev.terncode.connect.RetryHolds
import dev.terncode.connect.Secret
import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import dev.terncode.connect.fake.Answer
import dev.terncode.connect.fake.FakeClerk
import dev.terncode.connect.fake.FakeMachine
import dev.terncode.connect.fake.FakeRelay
import dev.terncode.connect.fake.MiniServer
import dev.terncode.connect.fake.Seen
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.fail

internal const val SESSION_TOKEN = "/tokens/t3-relay"
internal const val MACHINES = "/v1/environments"
internal const val EXCHANGE = "/v1/client/dpop-token"
internal const val MACHINE_TOKEN = "/oauth/token"

/** What lies on the disk; it outlives the vault objects and the processes that use it. */
class Disk {
    val rows = ConcurrentHashMap<Pair<String, String>, Secret>()
    val written = CopyOnWriteArrayList<Triple<String, String, Secret>>()

    /** Account ids that were written, deleted or erased. */
    val touched = CopyOnWriteArrayList<String>()
    val changes = AtomicInteger()

    fun of(account: String) = rows.filterKeys { it.first == account }.mapKeys { it.key.second }
}

/** The process ended here. Nothing catches it as a failed write, and nothing works afterwards. */
class Died : Error()

/**
 * [fails] and [dies] count the changes (writes and erases) of this object from 0. A failed change has no effect and the
 * next one works; after a death nothing works, not even a read.
 */
class FakeVault(private val disk: Disk, private val fails: (Int) -> Boolean = { false }, private val dies: Int? = null, private val lastOneCounts: Boolean = false) : AccountVault {
    private var changes = 0
    @Volatile private var dead = false
    @Volatile var refuses: (String) -> Boolean = { false }

    @Synchronized
    private fun change(account: String, key: String, action: () -> Unit) {
        alive()
        val n = changes++
        disk.changes.incrementAndGet()
        if (n == dies) {
            dead = true
            if (lastOneCounts) action()
            throw Died()
        }
        if (fails(n) || refuses(key)) throw IOException("synthetic: not written")
        disk.touched.add(account)
        action()
    }

    private fun alive() { if (dead) throw Died() }

    override fun read(accountId: String, key: String): Secret? { alive(); return disk.rows[accountId to key] }
    override fun write(accountId: String, key: String, value: Secret?) = change(accountId, key) {
        if (value == null) disk.rows.remove(accountId to key) else {
            disk.rows[accountId to key] = value
            disk.written.add(Triple(accountId, key, value))
        }
    }
    override fun accounts(): List<String> { alive(); return disk.rows.keys.map { it.first }.distinct().sorted() }
    override fun erase(accountId: String) = change(accountId, "erase") { disk.rows.keys.removeAll { it.first == accountId } }
}

/** One run of the app: new objects, the same disk, the same key and the same times named by the services. */
class Process(world: World, val vault: FakeVault) {
    /** reading: Clerk and the relay are allowed by whoever makes the ports, a machine's address by the account layer. */
    val policy = HostPolicy(true).apply { allow(world.config.clerkUrl); allow(world.config.relayUrl) }
    private val clock = ServerClock()
    val http = ConnectHttp(world.identity, policy, clock, RetryHolds({ world.millis }, world.holds), world.heard::add)
    val ports = AccountPorts(world.config, http, DpopProofs(world.key, clock), vault, "device-install-1", { world.millis }, { "acc-${world.ids.incrementAndGet()}" }, relayPatienceMillis = 400, opensAhead = world.opensAhead)
    val accounts = Accounts(ports)
}

class World : AutoCloseable {
    val clerk = FakeClerk()
    val machine = FakeMachine()
    val second = FakeMachine("env-synthetic-2")
    val relay = FakeRelay(clerk, machine).apply { others = listOf(second) }
    val config = ConnectConfig(clerk.publishableKey, "t3-relay", relay.origin)
    val identity = ConnectIdentity("TernCode/0.0.1 (JVM; unofficial third-party client)", "Tern Code (unofficial) · test")
    val key = SoftwareProofKey.generate()
    val disk = Disk()
    val holds = HashMap<String, Long>()
    val ids = AtomicInteger()

    /** Every secret the HTTP layer marked. */
    val heard = CopyOnWriteArrayList<Secret>()
    @Volatile var millis = System.currentTimeMillis()

    /** A request that nobody waits for would come at any time among those that are counted. */
    var opensAhead = false
    val servers: List<MiniServer> get() = listOf(clerk, relay, machine, second)

    fun start(vault: FakeVault = FakeVault(disk)) = Process(this, vault)

    override fun close() = servers.forEach { it.close() }

    fun right(strategy: String) = Secret(when (strategy) {
        "password" -> clerk.password
        "totp" -> clerk.totp
        "backup_code" -> clerk.backupCode
        else -> clerk.emailCode
    })

    /** Answers everything that is asked, with the first method offered, until the dialogue ends. */
    fun drive(flow: SignInFlow, from: Step? = null): Step {
        var step = from ?: flow.start(clerk.email)
        repeat(8) {
            step = when (val s = step) {
                is Step.Choose -> flow.choose(s.strategies.first())
                is Step.Answer -> flow.answer(right(s.strategy))
                is Step.Done, is Step.Stopped -> return s
            }
        }
        return fail("the dialogue does not end")
    }

    fun signIn(process: Process): T3Account = (drive(process.accounts.flow()) as Step.Done).account

    fun one(account: T3Account, id: String = machine.id): RelayMachine = account.machines().single { it.id == id }

    fun requests() = servers.sumOf { it.seen.size }

    /** Everything that was asked of all servers while [action] ran. */
    fun during(action: () -> Unit): List<Seen> {
        val before = servers.map { it.seen.size }
        action()
        return servers.zip(before).flatMap { (server, n) -> server.seen.drop(n) }
    }

    fun assertNothingSent(text: String? = null, action: () -> Unit) = assertEquals(emptyList<String>(), during(action).map { it.path }, text)

    val count = Count()

    inner class Count {
        val sessionToken get() = clerk.seen.count { it.path.endsWith(SESSION_TOKEN) }
        val removals get() = clerk.seen.count { it.path.endsWith("/remove") }
        val machines get() = relay.count(MACHINES)
        val exchange get() = relay.count(EXCHANGE)
        val connect get() = relay.seen.count { it.path.endsWith("/connect") }
        val machineToken get() = machine.count(MACHINE_TOKEN)
    }
}

internal fun world(test: World.() -> Unit) = World().use(test)

/** Puts something in front of the fake. Null: the fake answers. */
internal fun MiniServer.before(change: (Seen) -> Answer?) {
    val inner = handler
    handler = { change(it) ?: inner(it) }
}

/** One kind of request at one of the servers. */
internal class At(val server: World.() -> MiniServer, val path: (String) -> Boolean)

/** Until [restore] is called. */
internal class Fault(private val server: MiniServer, path: (String) -> Boolean, answer: ((Answer) -> Answer)) {
    private val inner = server.handler

    init { server.handler = { if (path(it.path)) answer(inner(it)) else inner(it) } }

    fun restore() { server.handler = inner }
}

/** Ends as a [ConnectFailure] and nothing else. */
internal fun failure(text: String? = null, call: () -> Unit): ConnectFailure {
    val thrown = runCatching(call).exceptionOrNull()
    assertTrue(thrown is ConnectFailure, "$text: expected a ConnectFailure, got ${thrown?.let { it::class.simpleName } ?: "no failure"}")
    return thrown as ConnectFailure
}

/**
 * Runs calls at the same time and holds what [match]es at the server until every call is either held there or waits for
 * another call. No timing is part of a result: a call that is late finds an open gate.
 */
internal class Gate(server: MiniServer, match: (Seen) -> Boolean) {
    private val open = CountDownLatch(1)
    private val held = AtomicInteger()

    init {
        val inner = server.handler
        server.handler = { r ->
            if (match(r)) { held.incrementAndGet(); open.await(30, TimeUnit.SECONDS) }
            inner(r)
        }
    }

    fun <T> run(vararg calls: () -> T): List<Result<T>> {
        val results = arrayOfNulls<Result<T>>(calls.size)
        val threads = calls.mapIndexed { i, call -> Thread { results[i] = runCatching(call) }.apply { isDaemon = true } }
        threads.first().start()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (held.get() == 0 && threads.first().isAlive && System.nanoTime() < deadline) Thread.sleep(2)
        threads.drop(1).forEach(Thread::start)
        var still = 0
        while (still < 5 && System.nanoTime() < deadline) {
            Thread.sleep(5)
            if (held.get() + threads.count { it.state in SETTLED } >= calls.size) still++ else still = 0
        }
        open.countDown()
        threads.forEach { it.join(30_000) }
        return results.map { checkNotNull(it) { "a call did not end" } }
    }

    private companion object {
        val SETTLED = setOf(Thread.State.BLOCKED, Thread.State.WAITING, Thread.State.TIMED_WAITING, Thread.State.TERMINATED)
    }
}
