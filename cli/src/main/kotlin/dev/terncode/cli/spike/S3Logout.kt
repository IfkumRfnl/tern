package dev.terncode.cli.spike

import dev.terncode.connect.ClerkClient
import dev.terncode.connect.ConnectFailure

/** Ends every session the spike's device token holds, or says plainly that it could not. */
class S3Logout(private val session: SpikeSession) {
    private val terminal = session.terminal

    /** Its own client: a new device token counts here even if it can only be kept in memory. */
    private val clerk = ClerkClient(session.http, session.world.config, session.stored("device token"), { session.stored(S3Spike.CLIENT)?.reveal() }) {
        session.keepIfPossible("device token", it)
    }

    /** Seen in the signed-in client during this run, so a later answer without them means they ended. */
    private val found = LinkedHashSet<String>()
    private var told = false

    fun run(entry: Entry): Outcome {
        val removed = if (clerk.hasDeviceToken) end(entry) else session.state.sent == 0
        entry.flag(REMOVED, removed)
        if (!removed) byHand()
        terminal.show("Please also do this in T3's own app:")
        terminal.show("  - Account page, devices: no spike sign-in should be left. (The spike app on the phone: sign out there.)")
        if (connected()) {
            terminal.show("  - Settings, Sharing & access on the machine: revoke today's \"T3 Connect\" entry of this PC, or let it end by itself within the hour.")
            if (session.stored("proof key") != null) terminal.show("  - The machine also remembers this device for approvals. Revoke it there: t3 auth connect-device revoke ${session.proofs.approvalCode}")
        }
        // Skipped means: files are deleted here, the sign-in itself has to be ended by hand.
        return if (removed) Outcome.PASSED else Outcome.SKIPPED
    }

    /** The device token stays until the sessions are gone or the user chose, knowing it, to delete it anyway. */
    private fun end(entry: Entry): Boolean {
        while (true) {
            val failure = try {
                session.http.policy.allow(session.world.config.clerkUrl)
                tryToEnd(entry) ?: return true
            } catch (e: StopRequested) {
                throw e
            } catch (e: VaultUnreadable) {
                throw e
            } catch (e: Throwable) {
                // A class that does not load, a disk that cannot be written: the way out stays.
                ConnectFailure("sign out", null, "internal_error", e.javaClass.simpleName.lowercase())
            }
            entry.failure(failure)
            terminal.show("Signing out did not work: ${failure.message}. A sign-in may be left at T3.")
            byHand()
            if (session.prompts.goOn("[Enter] try again   d delete the files here anyway and end it by hand   q stop:", "d") == "d") return false
        }
    }

    private fun byHand() {
        if (told) return
        told = true
        terminal.show("The sign-in could not be ended from here, or it is not known whether one is left. Please end it by hand:")
        (if (connected()) S3Spike.BY_HAND else S3Spike.SIGN_IN_BY_HAND).forEach { terminal.show("  $it") }
    }

    /**
     * Null when nothing is left: the known session and each one the signed-in client lists were removed. What another
     * client, or none, says about sessions proves nothing; nor does an empty list while an answer was lost.
     */
    private fun tryToEnd(entry: Entry): ConnectFailure? {
        val known = session.stored("session")?.reveal()
        val lost = session.stored(S3Login.ATTEMPT) != null
        var failure: ConnectFailure? = null
        val listed = try {
            clerk.liveSessions().also { if (it == null) failure = ConnectFailure("client sessions", null, "not_the_same_client") }
        } catch (e: ConnectFailure) {
            // Without a lost attempt the one session there can be is the known one.
            if (known == null || lost) failure = e
            null
        }
        found.addAll(listed.orEmpty())
        for (id in (listOfNotNull(known) + found).distinct()) {
            session.private(id)
            try {
                clerk.removeSession(id)
            } catch (e: ConnectFailure) {
                val gone = listed != null && id !in listed && (e.status == 404 || e.code in ALREADY_GONE)
                if (!gone) failure = failure ?: e
            }
        }
        listed?.let { entry.number("sessions_listed", it.size.toLong()) }
        if (failure == null && lost && known == null && found.isEmpty()) return ConnectFailure("client sessions", null, "lost_attempt_not_listed")
        return failure
    }

    /** True when a machine may have been asked, also if the record of it is gone. */
    private fun connected() = session.stored("device id") != null || !session.vault.exists && session.state.outcomes["connect"].let { it != null && it != Outcome.SKIPPED }

    companion object {
        const val REMOVED = "remote_session_removed"
        private val ALREADY_GONE = setOf("session_removed", "session_not_found")
    }
}
