package dev.terncode.cli.spike

import dev.terncode.cli.USER_AGENT
import dev.terncode.connect.ConnectConfig
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.ConnectHttp
import dev.terncode.connect.ConnectIdentity
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.HostPolicy
import dev.terncode.connect.RetryHolds
import dev.terncode.connect.Secret
import dev.terncode.connect.ServerClock
import dev.terncode.connect.SoftwareProofKey
import java.io.IOException
import java.nio.file.Path
import java.time.Instant
import okhttp3.HttpUrl

/** Everything a spike touches outside itself, so tests can replace it. */
class SpikeWorld(
    val terminal: Terminal,
    val config: ConnectConfig,
    /** `%LOCALAPPDATA%\TernCode\spike`, outside the repository. */
    val home: Path,
    /** Git-tracked `evidence/`: hashes and numbers only. */
    val evidence: Path,
    val protector: KeyProtector = Dpapi,
    val now: () -> Long = System::currentTimeMillis,
    val sleep: (Long) -> Unit = Thread::sleep,
    /** A bare host name from the machine, made an address. Null: not acceptable. */
    val tunnelAddress: (String) -> HttpUrl? = S2Spike::publicAddress,
)

/** One spike in progress: its screen, vault, state, result file and the guarded way to the network. */
class SpikeSession(val world: SpikeWorld, val spike: String, loopbackAllowed: Boolean) {
    private val ledger = SecretLedger()
    private val screen = ScrubbingTerminal(world.terminal, ledger)
    val terminal: Terminal = screen
    val prompts = Prompts(terminal)
    val vault = Vault(world.home, spike, world.protector, ::allowUnprotected)
    val state = SpikeState(world.home.resolve("$spike.state.json"), world.home.resolve("$spike.state.tmp"), world.now)
    private val result = ResultFile(world.evidence.resolve(spike.uppercase()), spike.uppercase(), state.run, ledger)
    private val hasher by lazy { Hasher(kept("salt") { Hasher.newSalt() }) }
    private var entry: Entry? = null

    /** Set when the service said to stay away: this run ends after the step. */
    var stopNow = false; private set

    val clock = ServerClock(world.now)
    val http = ConnectHttp(
        ConnectIdentity(USER_AGENT, "Tern Code (unofficial) · spike on PC"), HostPolicy(loopbackAllowed), clock,
        RetryHolds(world.now, state.hold, SpikeState::holdKey, state::save),
        onSecret = ledger::add,
        onTiming = { step, status, ms -> entry?.run { ms(step, ms); number("status $step", status.toLong()) } },
    )
    val proofs by lazy { DpopProofs(SoftwareProofKey.import(kept("proof key") { SoftwareProofKey.generate().export() }), clock) }
    val resultPath: Path get() = result.file

    /** From the vault, or made now and kept there. */
    fun kept(name: String, make: () -> Secret): Secret = (vault[name] ?: make().also { vault[name] = it }).also(ledger::add)

    fun stored(name: String): Secret? = vault[name]?.also(ledger::add)

    fun keep(name: String, value: Secret) {
        ledger.add(value)
        vault[name] = value
    }

    /** For the way out only: without a writable disk the value is good for as long as this window is open. */
    fun keepIfPossible(name: String, value: Secret) {
        try {
            keep(name, value)
        } catch (_: IOException) {
            terminal.show("The vault cannot be written. What signing out needs is only in this window now: please finish here.")
        }
    }

    /** Private, not a credential: the user's email, machine ids and addresses. Guarded the same way. */
    fun private(text: String) = text.lines().filter(String::isNotEmpty).forEach { ledger.add(Secret(it)) }

    fun showPrivate(text: String) = screen.showPrivate(text)

    fun bell() = screen.bell()

    /** Marks that something is about to be sent whose effect may outlive a lost answer. */
    fun aboutToIssue() {
        state.sent++
        state.save()
    }

    /** After a long wait: what is on disk counts, and what was typed meanwhile answers nothing. */
    fun reload() {
        vault.reload()
        if (!state.reload()) {
            terminal.show("The files of this spike were removed meanwhile.")
            throw StopRequested()
        }
        terminal.drain()
    }

    /** Runs [block] and writes what it found, also when it fails. [always]: its work counts even if that cannot be written. */
    fun record(step: String, always: Boolean = false, block: (Entry) -> Outcome): Outcome {
        val current = Entry(step, if (always) hasherOrAny() else hasher)
        entry = current
        var thrown: RuntimeException? = null
        var outcome = try {
            block(current)
        } catch (e: StopRequested) {
            thrown = e
            Outcome.PENDING
        } catch (e: VaultUnreadable) {
            thrown = e
            Outcome.FAILED
        } catch (e: ConnectFailure) {
            failed(current, e)
        } catch (e: Throwable) {
            // Errors too: a class that does not load must not keep the user from what has to be ended by hand.
            current.name("code", "internal_error")
            current.name("reason", e.javaClass.simpleName.lowercase())
            terminal.show("Something inside the spike went wrong (${e.javaClass.simpleName}). The step ended there.")
            Outcome.FAILED
        }
        entry = null
        outcome = write(current, outcome, always)
        state.outcomes[step] = outcome
        try { state.save() } catch (e: Exception) { if (!always) throw e }
        thrown?.let { throw it }
        return outcome
    }

    /** Cleaning up does not depend on the salt that is stored. */
    private fun hasherOrAny(): Hasher = try {
        hasher
    } catch (e: Throwable) {
        if (e is StopRequested || e is VaultUnreadable) throw e
        Hasher(Hasher.newSalt())
    }

    private fun write(current: Entry, outcome: Outcome, always: Boolean): Outcome {
        val json = current.json(outcome, Instant.ofEpochMilli(world.now()))
        if (runCatching { result.append(json) }.isSuccess) return outcome
        terminal.show("The result file could not be written: $resultPath")
        terminal.show("What it should say: $json")
        return if (outcome == Outcome.PASSED && !always) Outcome.FAILED else outcome
    }

    private fun failed(current: Entry, e: ConnectFailure): Outcome {
        current.failure(e)
        explain(e)
        if (e.code == USER_LOCKED) {
            state.hold[LOGIN] = world.now() + (e.retryAfterSeconds ?: LOCKED_SECONDS) * 1000L
            stopNow = true
        }
        return when {
            e.isApprovalPending -> Outcome.PENDING
            e.isBlock -> Outcome.BLOCKED
            else -> Outcome.FAILED
        }
    }

    private fun explain(e: ConnectFailure) {
        terminal.show()
        terminal.show("Stopped at: ${e.step}.  Answer: ${listOfNotNull(e.status?.let { "HTTP $it" }, e.code, e.reason).joinToString(", ")}")
        e.trace?.let { terminal.show("T3's trace number, if you want to report it: $it (only a hash of it is saved)") }
        val wait = e.retryAfterSeconds?.let { "${(it + 59) / 60} minutes" } ?: "a while"
        when {
            e.isBlock -> terminal.show("The service does not let this app do this. Tern Code does not work around that. Nothing is repeated.")
            e.code == USER_LOCKED -> terminal.show("T3's sign-in has locked this account for a time ($wait). Nothing more is tried; the command stops here.")
            e.code == ConnectFailure.WAIT_FIRST -> terminal.show("The service asked to wait. $wait left. Nothing was sent.")
            e.status == 429 -> terminal.show("Too many tries. This command sends nothing more there for $wait.")
            e.code == ConnectFailure.NOT_THE_SERVICE || e.code == "redirect_refused" ->
                terminal.show("Something else answered at that address: a network's sign-in page, or another program on this port. Nothing from it was used.")
        }
    }

    /** Asks before a host is contacted for the first time in this run. */
    fun contact(url: HttpUrl, what: String) {
        if (http.policy.permits(url)) return
        // The address is private, so the ledger would hide what is being agreed to.
        showPrivate("This will contact ${url.scheme}://${url.host}${if (url.port == HttpUrl.defaultPort(url.scheme)) "" else ":${url.port}"}  ($what)")
        prompts.agree("Type yes to allow it, q to stop:", "yes")
        http.policy.allow(url)
    }

    private fun allowUnprotected() {
        terminal.show("Windows' data protection (DPAPI) did not answer. Without it the spike's key is kept in a file that only the")
        terminal.show("file permissions of your Windows user protect; a program running as you, or an administrator, could read it.")
        prompts.agree("Type yes to go on that way, q to stop and try again later:", "yes")
    }

    /** Removes everything the spike stored on this PC. Returns what could not be removed. */
    fun wipe(): List<Path> = SpikeFiles.destroy(world.home, spike)

    fun close() = http.close()

    companion object {
        const val LOGIN = "login"
        private const val USER_LOCKED = "user_locked"
        private const val LOCKED_SECONDS = 3600
    }
}
