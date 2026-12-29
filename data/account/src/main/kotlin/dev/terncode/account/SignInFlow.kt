package dev.terncode.account

import dev.terncode.connect.ClerkFactor
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.Secret
import dev.terncode.connect.SignIn
import java.io.IOException

/**
 * One sign-in, step by step: the email, a code or the password, whatever else is asked for. Not thread-safe, off the main
 * thread. Nothing is sent by itself, and until it is complete everything of it is in memory only.
 */
class SignInFlow internal constructor(private val ports: AccountPorts) {
    sealed interface Step {
        /** [second]: a second factor; [newDevice]: the check for a device that is new to the account. */
        class Choose(val strategies: List<String>, val second: Boolean, val newDevice: Boolean) : Step

        /** [left] answers may still be given. */
        class Answer(val strategy: String, val wrong: Boolean, val left: Int) : Step
        class Done(val account: T3Account) : Step
        class Stopped(val reason: Stop) : Step
    }

    enum class Stop { NoUsableMethod, TooManyWrong, NotNamed, Unsupported, Refused, WaitFirst, Offline, NotStored }

    private var device: Secret? = null
    private var clientId: String? = null
    private val clerk = ports.clerk(null, { clientId }, { clientId = it }, { device = it })
    private var email: String? = null
    private var signIn: SignIn? = null
    private var factors: List<ClerkFactor> = emptyList()
    private var isSecond = false
    private var factor: ClerkFactor? = null
    private var wrong = 0
    private var steps = 0
    private var isOver = false

    /** What T3's sign-in offers that works without a redirect. */
    fun methods(): List<String> {
        val offered = clerk.environment()
        if (offered.usable.isEmpty() && offered.missing != null) throw ConnectFailure("environment", null, ConnectFailure.INCOMPLETE, offered.missing)
        return offered.usable.sortedBy(ORDER::indexOf)
    }

    fun start(email: String): Step = step {
        check(signIn == null) { "started already" }
        if (!clerk.hasDeviceToken) clerk.createClient()
        val started = clerk.start(email.trim())
        // Before any answer goes out it is known whose sessions a sign-out will have to find.
        if (!clerk.clientNamed) clerk.createClient()
        if (!clerk.clientNamed || clientId == null || !clerk.hasDeviceToken) return@step stopped(Stop.NotNamed)
        this.email = email.trim()
        signIn = started
        next(started)
    }

    /** Sends the code, where there is one to send. */
    fun choose(strategy: String): Step = step {
        val chosen = factors.firstOrNull { it.strategy == strategy } ?: error("not offered")
        val open = checkNotNull(signIn) { "not started" }
        if (chosen.strategy == EMAIL_CODE) if (isSecond) clerk.prepareSecond(open, chosen) else clerk.prepareFirst(open, chosen)
        factor = chosen
        Step.Answer(chosen.strategy, wrong = false, left = MOST_WRONG - wrong)
    }

    fun answer(code: Secret): Step = step {
        val open = checkNotNull(signIn) { "not started" }
        val asked = checkNotNull(factor) { "nothing was asked" }
        val replied = try {
            if (isSecond) clerk.attemptSecond(open, asked.strategy, code) else clerk.attemptFirst(open, asked.strategy, code)
        } catch (e: ConnectFailure) {
            if (e.code in WRONG) return@step if (++wrong >= MOST_WRONG) stopped(Stop.TooManyWrong) else Step.Answer(asked.strategy, wrong = true, left = MOST_WRONG - wrong)
            if (e.refused || e.notSent) throw e
            return@step lost(e)
        }
        next(replied)
    }

    /** Nothing of it stays here. What T3 may hold of an attempt that did not finish ends by itself. */
    fun cancel() {
        isOver = true
        device = null
    }

    private fun next(now: SignIn): Step = when (val next = now.next()) {
        is SignIn.Next.Complete -> complete(next.sessionId)
        is SignIn.Next.First -> offer(next.factors, second = false, newDevice = false)
        is SignIn.Next.Second -> offer(next.factors, second = true, newDevice = next.newDevice)
    }

    private fun offer(listed: List<ClerkFactor>, second: Boolean, newDevice: Boolean): Step {
        if (++steps > MOST_STEPS) return stopped(Stop.Unsupported)
        factors = listed
        isSecond = second
        factor = null
        return Step.Choose(listed.map { it.strategy }.distinct().sortedBy(ORDER::indexOf), second, newDevice)
    }

    /** The answer may have signed in though its reply is lost: the client says. Nothing is sent again. */
    private fun lost(failure: ConnectFailure): Step {
        val live = try {
            clerk.liveSessions().orEmpty()
        } catch (_: ConnectFailure) {
            throw failure
        }
        return if (live.size == 1) complete(live.single()) else throw failure
    }

    /** The session last: until it is there this is no account. What cannot be kept whole is taken back, here and at T3. */
    private fun complete(sessionId: String): Step {
        val id = ports.newId()
        try {
            ports.vault.write(id, Keys.DEVICE, checkNotNull(device))
            ports.vault.write(id, Keys.CLIENT, Secret(checkNotNull(clientId)))
            email?.takeIf { it.isNotEmpty() && '\n' !in it && '\r' !in it }?.let { ports.vault.write(id, Keys.EMAIL, Secret(it)) }
            ports.vault.write(id, Keys.SESSION, Secret(sessionId))
        } catch (_: IOException) {
            runCatching { ports.vault.erase(id) }
            runCatching { clerk.removeSession(sessionId) }
            return stopped(Stop.NotStored)
        }
        isOver = true
        return Step.Done(ports.account(id))
    }

    private fun stopped(why: Stop): Step {
        cancel()
        return Step.Stopped(why)
    }

    private fun step(work: () -> Step): Step {
        check(!isOver) { "this sign-in is over" }
        return try {
            work()
        } catch (e: ConnectFailure) {
            stopped(reasonOf(e))
        }
    }

    private fun reasonOf(e: ConnectFailure): Stop = when {
        e.code == ConnectFailure.WAIT_FIRST || e.status == TOO_MANY || (e.retryAfterSeconds ?: 0) > 0 -> Stop.WaitFirst.also { hold(e) }
        e.code == "no_usable_method" -> Stop.NoUsableMethod
        e.isBlock -> Stop.Unsupported
        e.status == null || e.status!! >= SERVER -> Stop.Offline
        e.refused -> Stop.Refused
        else -> Stop.Unsupported
    }

    /** A lock that Clerk names in its answer and not in a header. */
    private fun hold(e: ConnectFailure) {
        e.retryAfterSeconds?.let { ports.http.hold(ports.config.clerkUrl, it) }
    }

    private companion object {
        const val EMAIL_CODE = "email_code"
        const val MOST_WRONG = 3
        const val MOST_STEPS = 3
        const val TOO_MANY = 429
        const val SERVER = 500
        val ORDER = listOf(EMAIL_CODE, "password", "totp", "backup_code")
        val WRONG = setOf("form_code_incorrect", "form_password_incorrect")
    }
}
