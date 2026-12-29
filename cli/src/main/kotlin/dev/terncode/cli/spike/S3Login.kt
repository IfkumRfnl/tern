package dev.terncode.cli.spike

import dev.terncode.connect.ClerkClient
import dev.terncode.connect.ClerkFactor
import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.Secret
import dev.terncode.connect.SignIn

/** The sign-in dialogue: email, then a code or password, then whatever else is asked for by name. */
class S3Login(private val session: SpikeSession, private val clerk: ClerkClient) {
    private val terminal = session.terminal
    private val prompts = session.prompts

    /** Returns the session id. Wrong answers may be typed again, three times in all; nothing is sent by itself. */
    fun run(entry: Entry): String {
        val email = prompts.email("Email of your T3 account (you see it while you type; Enter or q stops):")
        session.private(email)
        entry.hash("email", email)
        if (!clerk.hasDeviceToken) clerk.createClient()
        entry.flag("client_from_get", clerk.hasDeviceToken)
        val signIn = clerk.start(email)
        if (!clerk.hasDeviceToken) throw ConnectFailure("sign-in", null, "unexpected_answer", "device_token_missing")
        // Before any answer is sent it is known whose sessions signing out will have to find.
        if (!clerk.clientNamed) clerk.createClient()
        if (!clerk.clientNamed) throw ConnectFailure("sign-in", null, "unexpected_answer", "client_not_named")
        var next = signIn.next()
        var steps = 0
        while (next !is SignIn.Next.Complete) {
            if (++steps > MAX_STEPS) throw ConnectFailure("sign-in", null, "unsupported_step", "too_many_steps")
            next = when (next) {
                is SignIn.Next.First -> first(signIn, next.factors, entry)
                is SignIn.Next.Second -> second(signIn, next, entry)
                is SignIn.Next.Complete -> next
            }
        }
        return next.sessionId
    }

    private fun first(signIn: SignIn, factors: List<ClerkFactor>, entry: Entry): SignIn.Next {
        val factor = choose(factors)
        entry.name("first_factor", factor.strategy)
        if (factor.strategy == "email_code") clerk.prepareFirst(signIn, factor)
        return answer(factor) { clerk.attemptFirst(signIn, factor.strategy, it) }
    }

    private fun second(signIn: SignIn, next: SignIn.Next.Second, entry: Entry): SignIn.Next {
        terminal.show(if (next.newDevice) "T3's sign-in asks for a check because this is a new device." else "Your account asks for a second factor.")
        val factor = choose(next.factors)
        entry.name(if (next.newDevice) "new_device_check" else "second_factor", factor.strategy)
        if (factor.strategy == "email_code") clerk.prepareSecond(signIn, factor)
        return answer(factor) { clerk.attemptSecond(signIn, factor.strategy, it) }
    }

    private fun choose(factors: List<ClerkFactor>): ClerkFactor {
        if (factors.size == 1) return factors.single()
        factors.forEachIndexed { i, f -> terminal.show("  ${i + 1}  ${LABELS[f.strategy]}") }
        return factors[prompts.index("Which one? (number, q to stop)", factors.size)]
    }

    private fun answer(factor: ClerkFactor, send: (Secret) -> SignIn): SignIn.Next {
        var tries = 0
        while (true) {
            val typed = prompts.secret("${LABELS[factor.strategy]}:", KINDS.getValue(factor.strategy))
            try {
                return attempt { send(typed).next() }
            } catch (e: ConnectFailure) {
                if (e.code !in WRONG_ANSWER || ++tries >= MAX_TRIES) throw e
                terminal.show("Not accepted (${e.code}). You can type it again.")
            }
        }
    }

    /**
     * Any answer may be the one that signs in, and its reply may be lost. So it is written down before it is sent,
     * and crossed out only when the service said that no session exists. [S3Spike] crosses it out after it has
     * stored the session.
     */
    private fun attempt(send: () -> SignIn.Next): SignIn.Next {
        session.vault[ATTEMPT] = Secret("sent")
        session.aboutToIssue()
        val next = try {
            send()
        } catch (e: ConnectFailure) {
            if (e.refused || e.notSent || e.reason.orEmpty().startsWith("needs_")) session.vault.remove(ATTEMPT)
            throw e
        }
        if (next !is SignIn.Next.Complete) session.vault.remove(ATTEMPT)
        return next
    }

    companion object {
        /** In the vault while it is not known whether a sign-in went through. */
        const val ATTEMPT = "sign-in attempt"
        private const val MAX_TRIES = 3
        private const val MAX_STEPS = 3
        private val WRONG_ANSWER = setOf("form_code_incorrect", "form_password_incorrect")
        private val KINDS = mapOf("email_code" to Prompts.SecretKind.DIGITS, "password" to Prompts.SecretKind.PASSWORD, "totp" to Prompts.SecretKind.DIGITS, "backup_code" to Prompts.SecretKind.BACKUP)
        private val LABELS = mapOf("email_code" to "Code sent to your email", "password" to "Password", "totp" to "Code from your authenticator app", "backup_code" to "Backup code")
    }
}
