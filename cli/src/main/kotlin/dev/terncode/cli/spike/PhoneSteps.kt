package dev.terncode.cli.spike

/** Steps done by hand on the phone. The spike app is a later task: until it exists they are recorded as pending. */
class PhoneSteps(private val session: SpikeSession) {
    private val terminal = session.terminal
    private val prompts = session.prompts

    fun step(id: String, title: String, lines: List<String>, numbers: List<String>, needs: String? = null, before: () -> Unit = {}, after: () -> Unit = {}) =
        Step(id, title, lines) { entry ->
            if (needs != null && session.state.outcomes[needs] != Outcome.PASSED) {
                terminal.show("Left out: the step it follows was not done.")
                return@Step Outcome.SKIPPED
            }
            before()
            when (prompts.choice("How did it go?  w worked   f failed   n not done yet   q stop:", "w", "f", "n")) {
                "w" -> {
                    numbers.forEach { what -> prompts.number("$what, a number from the app (Enter to leave out, q stop):")?.let { entry.number(what, it) } }
                    after()
                    Outcome.PASSED
                }
                "f" -> {
                    prompts.code("The error code the app shows, or Enter if none, q stop:")?.let { entry.name("code", it) }
                    terminal.show("Noted as failed.")
                    Outcome.FAILED
                }
                else -> Outcome.SKIPPED.also { entry.flag("phone_pending", true) }
            }
        }

    companion object {
        val S2_PAIR = listOf(
            "Phone: Wi-Fi off, mobile data on. Spike app: Pair.",
            "Make a new pairing link on the PC. Use the T3 Connect address as host and the link's code.",
            "The app must show: the route (T3 Connect address), \"paired\", the thread count,",
            "handshake ms and round trip ms. Never the code or a token.",
        )
        val S2_AGAIN = listOf(
            "Phone: at least 70 minutes after pairing, mobile data, reopen the spike app.",
            "The app must show: \"renewed at the machine\" (no new code asked), the thread count,",
            "handshake ms and round trip ms.",
        )
        val S2_APPROVAL = listOf(
            "PC: T3 Settings, Sharing & access, turn on \"Require approval for new devices\".",
            "Phone: remove the pairing in the spike app and pair again with a new link.",
            "The app must show either \"paired\" or \"waiting for approval\" with a code like ABCD-2345.",
            "T3's source says the setting concerns T3 Connect sign-ins only, so \"paired\" is expected.",
            "Afterwards put the setting back to what it was.",
        )
        val S2_TAILSCALE = listOf(
            "Only if Tailscale is on the PC and the phone; otherwise answer n.",
            "PC: t3 pair --tailscale. Note: T3 says this publishes the server in your tailnet until you remove it.",
            "Phone: mobile data with Tailscale on, pair with that link.",
            "The app must show: the route (tailnet), \"paired\", thread count, handshake ms, round trip ms.",
        )
        val S3_SIGN_IN = listOf(
            "Phone: mobile data. Spike app: sign in, open the inbox.",
            "The app must show: \"signed in\", the machine count, \"live\", the thread count,",
            "sign-in to first inbox in ms; and after an hour away: foreground to live in ms.",
            "Never the email, a code or a token after they were typed.",
        )
        val S3_APPROVAL = listOf(
            "PC: T3 Settings, Sharing & access, turn on \"Require approval for new devices\".",
            "Phone: clear the spike app's data, sign in again.",
            "The app must show \"waiting for approval\" with a code like ABCD-2345; the PC shows the same code.",
            "Approve it on the PC: the app must go to \"live\" by itself. Afterwards put the setting back.",
        )
    }
}
