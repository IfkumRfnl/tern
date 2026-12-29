package dev.terncode.cli.spike

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.MachineClient

/** S2: after its token has expired, each pairing renews at its machine without a new code. Proven once per pairing. */
class S2Recheck(private val session: SpikeSession, private val book: PairingBook, private val client: (Pairing) -> MachineClient) {
    private val terminal = session.terminal
    private val prompts = session.prompts

    fun run(entry: Entry): Outcome {
        val slots = S2Spike.SLOTS.filter { book.current(it) != null }
        var failure: ConnectFailure? = null
        for (slot in slots) {
            try {
                recheckSlot(slot, entry)
            } catch (e: ConnectFailure) {
                terminal.show("${S2Spike.LABELS[slot]}: ${e.message}")
                failure = failure ?: e
            }
        }
        failure?.let { throw it }
        val open = slots.filter { book.current(it)?.proof != Pairing.Proof.PROVEN }
        if (open.isEmpty()) return Outcome.PASSED
        terminal.show("This is not proven after expiry: ${open.joinToString { S2Spike.LABELS.getValue(it) }}. Doing this step again asks before it waits, and leaves out what is proven.")
        return Outcome.FAILED
    }

    /** One slot, from where it got to. What was proven is not done again, and no second wait starts unasked. */
    private fun recheckSlot(slot: String, entry: Entry) {
        val known = book.current(slot) ?: return
        if (known.proof == Pairing.Proof.NONE) {
            if (!waitFor(known)) return
            renewAfterExpiry(book.current(slot) ?: return, entry)
        }
        val pairing = book.current(slot) ?: return
        if (pairing.proof == Pairing.Proof.RENEWED) useRenewed(pairing, entry)
        entry.flag("${slot}_renewed_after_expiry", pairing.proof == Pairing.Proof.PROVEN)
    }

    /** False when the user would rather not wait a second time. */
    private fun waitFor(pairing: Pairing): Boolean {
        val due = PairingBook.due(pairing.slot)
        val left = (session.state.due[due] ?: 0) - session.world.now()
        if (left > 0 && pairing.tokens.size > 1) {
            terminal.show("${S2Spike.LABELS[pairing.slot]} was renewed lately. Its new token expires in about ${(left + 59_999) / 60_000} minutes; only then can this be proven.")
            if (prompts.choice("Type w to wait that long, Enter to leave it for now, q to stop:", "w", "").isEmpty()) return false
        }
        Waiter(session).until(due, "The second connection (${S2Spike.LABELS[pairing.slot]})")
        return true
    }

    private fun useRenewed(pairing: Pairing, entry: Entry) {
        val machine = client(pairing)
        val token = pairing.tokens.last()
        val accepted = machine.session(token).authenticated
        entry.flag("${pairing.slot}_new_token_accepted", accepted)
        if (!accepted) return book.proven(pairing, Pairing.Proof.NONE)
        val threads = MachineProbe(session.http, machine, token).liveInbox(entry)
        book.proven(pairing, Pairing.Proof.PROVEN)
        terminal.show("${S2Spike.LABELS[pairing.slot]}: reached again without a new code, $threads threads.")
    }

    /** The old token is past its lifetime and refused, by the same machine's clock, and a new one is issued. */
    private fun renewAfterExpiry(pairing: Pairing, entry: Entry) {
        val slot = pairing.slot
        val machine = client(pairing)
        val old = pairing.tokens.last()
        // Asked after the machine answered once, so its clock is known.
        val age = session.clock.epochSeconds(pairing.base) - pairing.issuedAt
        val refused = !machine.session(old).authenticated
        val renewed = machine.renew(old)
        val lifetime = pairing.lifetime
        pairing.proof = if (refused && lifetime > 0 && age >= lifetime) Pairing.Proof.RENEWED else Pairing.Proof.NONE
        book.issued(pairing, renewed, session.clock.epochSeconds(pairing.base))
        entry.flag("${slot}_renewed", true)
        entry.number("${slot}_token_age_s", age)
        entry.number("${slot}_token_lifetime_s", lifetime)
        entry.flag("${slot}_old_token_refused", refused)
        terminal.show("${S2Spike.LABELS[slot]}: renewed without a new code, token age ${age / 60} minutes.")
    }
}
