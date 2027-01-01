package dev.terncode.cli.spike

import dev.terncode.connect.ClerkClient
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.JwtPeek
import dev.terncode.connect.MachineClient
import dev.terncode.connect.RelayClient
import dev.terncode.connect.RelayMachine
import dev.terncode.connect.Secret
import java.util.UUID

/** S3 of the plan (4.4.12): sign in with a T3 account, reach a machine through T3 Connect, clean up. */
class S3Spike(private val session: SpikeSession, private val chosen: Int?) {
    private val terminal = session.terminal
    private val prompts = session.prompts
    private val config = session.world.config
    private val relay by lazy { RelayClient(session.http, config, session.proofs, nowMillis = session.world.now) }
    private val clerk by lazy {
        ClerkClient(session.http, config, session.stored("device token"), { session.stored(CLIENT)?.reveal() }, { session.keep(CLIENT, Secret(it)) }) { session.keep("device token", it) }
    }
    private val phone = PhoneSteps(session)
    private val clerkHost = "${config.clerkUrl.host} (T3's sign-in service, run by Clerk)"
    private val relayHost = "${config.relayUrl.host} (T3's relay)"

    val steps: List<Step> = listOf(
        Step("methods", "Which sign-in methods does T3 offer?", listOf(
            "Reads the public sign-in settings. No account, no email, no password.",
        ), listOf(clerkHost), run = ::methods),
        Step("login", "Sign in", listOf(
            "You type your email: you see it, and only a salted hash of it is saved. Then a code or your password:",
            "nothing is shown while you type it, and it is not saved or logged. The sign-in this makes is stored encrypted for your Windows user and removed at the end.",
        ), listOf(clerkHost), orStop = WITHOUT_LOGIN, run = ::login),
        Step("token", "Get a token for the relay", listOf("Asks for T3's short-lived relay token and looks at its lifetime and the names of its fields."), listOf(clerkHost), run = ::token),
        Step("machines", "List your machines", listOf("Asks the relay which machines your account has. Only the count and the kind of address are saved."), listOf(clerkHost, relayHost), run = ::machines),
        Step("exchange", "Exchange for a key-bound token", listOf("Trades the token for one bound to this spike's own key. Asks for two scopes: environment:connect and environment:status."), listOf(clerkHost, relayHost), run = ::exchange),
        Step("connect", "Connect to one machine", listOf(
            "Connects to one of your machines and counts its threads. Nothing is changed on it and no thread is read further.",
            "T3 gives such a session everything (read, write, approve devices) for one hour. This command keeps its token in",
            "memory only and forgets it when it ends; until the hour is over you can end it in T3 Settings, Sharing & access.",
            "The machine's list of connected clients will show one more \"T3 Connect\" entry (T3 sets that name; it says Android).",
        ), listOf(clerkHost, relayHost, "the machine you choose, at the address the relay names (asked again)")) { connect(it, again = false) },
        phone.step("phone-sign-in", "Phone: sign in on mobile data", PhoneSteps.S3_SIGN_IN, listOf("sign-in to first inbox ms", "foreground to live ms", "thread count")),
        phone.step("phone-approval", "Phone: device approval", PhoneSteps.S3_APPROVAL, emptyList()),
        Step("connect-again", "Connect again after 61 minutes", listOf(
            "Waits until 61 minutes after the first connection, then connects again without signing in.",
        ), listOf(clerkHost, relayHost, "the same machine"), run = ::connectAgain),
        Step("logout", "Sign out and remove everything", listOf(
            "Ends the spike's sign-in at T3's sign-in service and deletes its files on this PC.",
        ), listOf(clerkHost), always = true) { entry ->
            entry.flag(S3Logout.REMOVED, false) // until it is known to be true, whatever happens
            S3Logout(session).run(entry)
        },
    )

    private fun methods(entry: Entry): Outcome {
        session.http.policy.allow(config.clerkUrl)
        val environment = clerk.environment()
        terminal.show("Usable here: ${environment.usable.joinToString().ifEmpty { "none" }}")
        terminal.show("Offered in all: ${(environment.firstFactors + environment.social).joinToString()}")
        entry.names("first_factors", environment.firstFactors)
        entry.names("second_factors", environment.secondFactors)
        entry.names("social", environment.social)
        entry.names("usable", environment.usable)
        entry.number("minimum_version_rules", environment.minimumVersionRules.toLong())
        environment.captchaAtSignUp?.let { entry.flag("captcha_at_sign_up", it) }
        environment.nativeApi?.let { entry.flag("native_api", it) }
        if (environment.nativeApi == false) throw ConnectFailure("environment", 200, "native_api_disabled")
        if (environment.usable.isEmpty() && environment.missing != null) throw ConnectFailure("environment", 200, ConnectFailure.INCOMPLETE, environment.missing)
        if (environment.usable.isEmpty()) throw ConnectFailure("environment", 200, "no_usable_method")
        return Outcome.PASSED
    }

    private fun login(entry: Entry): Outcome {
        if (session.stored("session") != null) {
            terminal.show("Already signed in. To sign in anew, run the logout step first.")
            return Outcome.PASSED
        }
        session.state.hold[SpikeSession.LOGIN]?.let { until -> waitForLock(until) }
        if (session.stored(S3Login.ATTEMPT) != null) {
            terminal.show("The answer to the last sign-in was lost; it may have gone through. Sign out first:  tern s3 logout  and start again.")
            throw ConnectFailure("sign-in", null, "earlier_attempt_unknown")
        }
        agreeToRisk()
        session.http.policy.allow(config.clerkUrl)
        val id = S3Login(session, clerk).run(entry)
        session.keep("session", Secret(id))
        session.vault.remove(S3Login.ATTEMPT)
        entry.name("storage", session.vault.protection)
        terminal.show("signed-in")
        return Outcome.PASSED
    }

    private fun waitForLock(until: Long) {
        val left = until - session.world.now()
        if (left > 0) throw ConnectFailure("sign-in", null, ConnectFailure.WAIT_FIRST, "user_locked", retryAfterSeconds = ((left + 999) / 1000).toInt())
    }

    /** Plan 4.4.9: told once, before the first sign-in. */
    private fun agreeToRisk() {
        if ("risk" in session.state.agreed) return
        RISK.forEach(terminal::show)
        prompts.agree("Type agree to go on, q to stop:", "agree")
        session.state.agreed.add("risk")
        session.state.save()
    }

    private fun token(entry: Entry): Outcome {
        val peek = JwtPeek(sessionToken())
        entry.claims(peek.claimNames)
        peek.lifetimeSeconds?.let { entry.number("lifetime_s", it) }
        val expected = AUDIENCE in peek.audiences
        entry.flag("audience_is_t3_code_relay", expected)
        peek.subject?.let { entry.hash("user", it) }
        terminal.show("Audience ${if (expected) AUDIENCE else "is not the expected one"}, lifetime ${peek.lifetimeSeconds} s, fields: ${peek.claimNames.joinToString()}")
        if (!expected) throw ConnectFailure("session token", 200, "wrong_audience")
        return Outcome.PASSED
    }

    private fun machines(entry: Entry): Outcome {
        val machines = list(entry)
        entry.number("machines", machines.size.toLong())
        entry.names("kinds", machines.map { it.kind }.distinct())
        machines.forEachIndexed { i, m -> entry.hash("machine ${i + 1}", m.id) }
        show(machines)
        return Outcome.PASSED
    }

    private fun exchange(entry: Entry): Outcome {
        val token = sessionToken()
        session.http.policy.allow(config.relayUrl)
        val relayToken = relay.exchange(token)
        entry.scopes(relayToken.scopes)
        entry.number("lifetime_s", relayToken.expiresInSeconds)
        terminal.show("Relay token for ${relayToken.expiresInSeconds} s, scopes: ${relayToken.scopes.joinToString()}")
        return Outcome.PASSED
    }

    private fun connectAgain(entry: Entry): Outcome {
        if ("connect-again" !in session.state.due) {
            terminal.show("There was no successful connection to repeat.")
            return Outcome.SKIPPED
        }
        Waiter(session).until("connect-again", "The second connection")
        val first = session.state.due.getValue("connect-again") - RECHECK_MINUTES * 60_000
        entry.number("since_first_s", (session.world.now() - first) / 1000)
        return connect(entry, again = true)
    }

    private fun connect(entry: Entry, again: Boolean): Outcome {
        val machine = pick(list(entry), again)
        entry.hash("machine", machine.id)
        session.contact(machine.httpBase, "your machine")
        val started = System.nanoTime()
        val grant = relay.connect(machine, session.kept("device id") { Secret(UUID.randomUUID().toString()) }.reveal(), ::sessionToken)
        if (!session.http.policy.permits(grant.httpBase)) session.contact(grant.httpBase, "your machine, at a second address")
        val client = MachineClient(session.http, session.proofs, grant.httpBase)
        val descriptor = client.descriptor()
        entry.serverVersion(descriptor.serverVersion)
        // Checked before the one-time credential is sent anywhere.
        if (descriptor.id != machine.id) throw ConnectFailure("descriptor", 200, "unexpected_answer", "other_machine")
        val token = try {
            client.exchange(grant.credential)
        } catch (e: ConnectFailure) {
            if (e.isApprovalPending) approvalText()
            throw e
        }
        entry.scopes(token.scopes)
        entry.number("lifetime_s", token.expiresInSeconds)
        val threads = MachineProbe(session.http, client, token.token).liveInbox(entry)
        entry.ms("whole connection", (System.nanoTime() - started) / 1_000_000)
        session.keep("machine", Secret(machine.id))
        if (!again) session.state.remember("connect-again", RECHECK_MINUTES)
        terminal.show("Connected. Session for ${token.expiresInSeconds} s, $threads threads, scopes: ${token.scopes.joinToString()}")
        return Outcome.PASSED
    }

    private fun approvalText() {
        terminal.show("Your machine asks for approval of this device. It shows the code ${session.proofs.approvalCode}.")
        terminal.show("Approve it there (T3 Settings, Sharing & access, or: t3 auth connect-device approve ${session.proofs.approvalCode}), then try again. It waits 10 minutes.")
    }

    private fun pick(machines: List<RelayMachine>, again: Boolean): RelayMachine {
        if (machines.isEmpty()) throw ConnectFailure("machines", 200, "no_machines")
        val before = session.stored("machine")?.reveal()
        // The second connection is a measurement of the first one's machine, and of no other.
        if (again) return machines.firstOrNull { it.id == before } ?: throw ConnectFailure("machines", 200, "same_machine_not_listed")
        chosen?.let { return machines.getOrNull(it - 1) ?: throw ConnectFailure("machines", 200, "no_such_machine") }
        if (machines.size == 1) return machines.single()
        show(machines)
        return machines[prompts.index("Which machine? (number, q to stop)", machines.size)]
    }

    private fun show(machines: List<RelayMachine>) = machines.forEachIndexed { i, m -> terminal.show("  ${i + 1}  ${ScreenText.label(m.label)}  (${m.kind})") }

    private fun list(entry: Entry): List<RelayMachine> {
        val token = sessionToken()
        session.http.policy.allow(config.relayUrl)
        val listed = relay.machines(token)
        entry.number("unusable_machines", listed.unusable.toLong())
        if (listed.unusable > 0) terminal.show("${listed.unusable} of the entries cannot be used (no usable id or address) and are left out.")
        return listed.usable
    }

    private fun sessionToken(): Secret {
        session.http.policy.allow(config.clerkUrl)
        val id = session.stored("session")?.takeIf { clerk.hasDeviceToken } ?: throw ConnectFailure("token", null, "not_signed_in")
        return clerk.sessionToken(id.reveal())
    }

    companion object {
        const val AUDIENCE = "t3-code-relay"
        const val RECHECK_MINUTES = 61L

        /** Vault: the Clerk client that signed in. */
        const val CLIENT = "client"
        val IDS = listOf("methods", "login", "token", "machines", "exchange", "connect", "phone-sign-in", "phone-approval", "connect-again", "logout")
        val SIGN_IN_BY_HAND = listOf("T3's own app, account page, devices: end \"Tern Code\" or an unknown device of today.")
        val BY_HAND = SIGN_IN_BY_HAND + listOf(
            "If it connected: T3 Settings, Sharing & access on the machine: revoke today's \"T3 Connect\" entry of this PC (it ends by itself",
            "within the hour) and, under the devices remembered for approval, this one.",
        )
        private val WITHOUT_LOGIN = listOf(
            "The steps after this need the sign-in, so the run stops here.",
            "  To sign in: run  tern s3  again. Progress is kept.",
            "  To end it here: run  tern s3 logout  which also removes what is stored.",
        )

        val RISK = listOf(
            "Before you sign in, please read this once:",
            "  Tern Code is not made by T3. T3 has neither allowed nor forbidden clients like this one.",
            "  T3 could, in principle, act against an account used from an unofficial client.",
            "  Nothing in T3's published code suggests that it does, but nobody can promise it.",
            "  If T3's service refuses this client, it stops. It never pretends to be T3's app.",
            "  Your machine will list one more connected client and remember this device until you revoke it.",
            "  Nothing else on your machines is changed, and the official app keeps working.",
        )
    }
}
