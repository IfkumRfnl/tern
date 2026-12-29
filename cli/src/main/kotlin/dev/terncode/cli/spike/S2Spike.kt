package dev.terncode.cli.spike

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.MachineClient
import dev.terncode.connect.PairingLink
import dev.terncode.connect.SafeName
import dev.terncode.connect.Secret
import dev.terncode.connect.isLoopback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** S2 of the plan (4.4.12): direct pairing, the routes to a machine, renewal, revocation. No T3 account. */
class S2Spike(private val session: SpikeSession) {
    private val terminal = session.terminal
    private val prompts = session.prompts
    private val phone = PhoneSteps(session)
    private val book = PairingBook(session)

    val steps: List<Step> = listOf(
        Step("host", "How T3 runs on this PC", listOf("Two questions. Look at T3, nothing is sent."), run = ::host),
        Step("pair", "Pair with your T3 server", listOf(
            "Make a pairing link on this PC:  t3 pair --label tern-spike   (or T3 Settings, Sharing & access)",
            "Links last 5 minutes. Copy it and paste it below, one line. It is not shown, saved or logged.",
            "The pairing may only read: scopes orchestration:read and relay:read.",
            "T3 lists a pairing under its link's label: \"tern-spike\", or \"t3 pair\" if you gave none.",
        ), listOf("your own T3 server, at the address in the link (asked again)"), run = ::pair),
        Step("routes", "Which ways lead to this machine?", listOf("Asks your T3 server for its LAN, tailnet and T3 Connect addresses. Only kinds and hashes are saved."), listOf("your own T3 server"), run = ::routes),
        Step("tunnel", "Pair at the T3 Connect address", listOf(
            "The main question of this spike: does the public address accept an ordinary pairing link?",
            "Make a second pairing link, as before, and paste it. Only its code is used, at the T3 Connect address.",
        ), listOf("your machine's T3 Connect address (asked again)"), run = ::tunnel),
        phone.step("phone-pair", "Phone: pair on mobile data", PhoneSteps.S2_PAIR, NUMBERS, before = ::offerAddress) { session.state.remember("phone-again", PairingBook.RECHECK_MINUTES) },
        phone.step("phone-approval", "Phone: approval for new devices", PhoneSteps.S2_APPROVAL, emptyList()),
        phone.step("phone-tailscale", "Phone: Tailscale", PhoneSteps.S2_TAILSCALE, NUMBERS),
        Step("recheck", "Connect again after 70 minutes", listOf(
            "Waits until 70 minutes after each pairing, when its token has expired, then renews it at the machine without a new code.",
        ), listOf("your own T3 server, and the T3 Connect address if you paired there"), run = ::recheck),
        phone.step("phone-again", "Phone: reopen after 70 minutes", PhoneSteps.S2_AGAIN, NUMBERS, needs = "phone-pair", before = { Waiter(session).until("phone-again", "The phone re-check") }),
        Step("revoke", "Revoke the pairings", listOf(
            "T3 Settings, Sharing & access: revoke every \"tern-spike\" (or \"t3 pair\") entry of today, the phone's too.",
            "Then go on: this checks that T3 now refuses each pairing this spike made. The phone must show \"pairing revoked\" when reopened.",
        ), listOf("your own T3 server, and the T3 Connect address if you paired there"), run = ::revoke),
        Step("clean", "Remove everything", listOf("Deletes the spike's files on this PC."), always = true, run = ::clean),
    )

    private fun host(entry: Entry): Outcome {
        val how = prompts.choice("How does T3 run here?  1 desktop app   2 background service or terminal   3 not sure   q stop:", "1", "2", "3")
        entry.name("t3_runs_as", mapOf("1" to "desktop_app", "2" to "service_or_cli").getOrDefault(how, "unknown"))
        val link = prompts.choice("Does Settings, Sharing & access offer to create a pairing link?  y n, or Enter if you did not look, q stop:", "y", "n", "")
        entry.name("pairing_link_in_settings", mapOf("y" to "yes", "n" to "no").getOrDefault(link, "unknown"))
        return Outcome.PASSED
    }

    private fun pair(entry: Entry): Outcome {
        val link = readLink()
        entry.name("link_kind", link.kind.name.lowercase())
        entry.flag("link_https", link.base.isHttps)
        val base = localForm(link) ?: return Outcome.PENDING
        entry.flag("used_loopback_form", base != link.base)
        session.contact(base, "your T3 server")
        pairAt("pair", base, link.credential, entry)
        terminal.show("pair-ok")
        return Outcome.PASSED
    }

    /** Plain HTTP only goes to this PC itself. A LAN or tailnet link made here names this same server, so its loopback form is offered. */
    private fun localForm(link: PairingLink): HttpUrl? {
        if (link.base.isHttps || link.kind == PairingLink.Kind.LOOPBACK) return link.base
        if (link.kind == PairingLink.Kind.PUBLIC) throw ConnectFailure("pairing link", null, "bad_pairing_link", "plain_http")
        terminal.show("The link uses plain http to a ${if (link.kind == PairingLink.Kind.LAN) "LAN" else "tailnet"} address. This spike sends plain http only inside this PC.")
        terminal.show("If the link was made on this PC, the same server answers at 127.0.0.1, port ${link.base.port}.")
        if (prompts.choice("Type yes if the link was made on this PC, n if not, q to stop:", "yes", "n") == "yes") return link.base.newBuilder().host("127.0.0.1").build()
        terminal.show("Nothing was sent. Two ways on: make the link on this PC, or make an https one on the other machine with  t3 pair --tailscale")
        terminal.show("(it publishes that server in your tailnet until you take it down). Then do this step again.")
        return null
    }

    private fun pairAt(slot: String, base: HttpUrl, code: Secret, entry: Entry) {
        val machine = MachineClient(session.http, session.proofs, base)
        val descriptor = machine.descriptor()
        entry.serverVersion(descriptor.serverVersion)
        entry.flag("renewal_offered", descriptor.renews)
        descriptor.protocol?.let { entry.number("protocol", it) }
        val id = descriptor.id ?: throw ConnectFailure("descriptor", 200, ConnectFailure.NOT_THE_SERVICE, "machine_id")
        session.private(id)
        val known = book.all().lastOrNull { it.state == Pairing.State.HELD }?.machine
        if (known != null && known != id) throw ConnectFailure("descriptor", 200, "other_machine")
        entry.hash("machine", id)
        val pairing = book.begin(slot, base, id)
        val token = try {
            machine.exchange(code, SCOPES)
        } catch (e: Exception) {
            if (e is ConnectFailure) book.failed(pairing, e)
            entry.flag("possible_leftover", pairing.unknown)
            if (pairing.unknown) leftover(pairing)
            throw e
        }
        book.issued(pairing, token, session.clock.epochSeconds(base))
        entry.scopes(token.scopes)
        entry.number("lifetime_s", token.expiresInSeconds)
        entry.name("storage", session.vault.protection)
        machine.session(token.token).let {
            it.policy?.let { policy -> entry.name("policy", policy) }
            entry.names("bootstrap_methods", it.bootstrapMethods)
        }
        val threads = MachineProbe(session.http, machine, token.token).liveInbox(entry)
        terminal.show("Paired. $threads threads, scopes: ${token.scopes.joinToString()}")
    }

    private fun leftover(pairing: Pairing) {
        terminal.show("The code was sent at ${pairing.at()}, but no usable answer came back: T3 may have made a pairing anyway.")
        terminal.show("This spike cannot check or end it. T3 Settings, Sharing & access: revoke any entry from ${pairing.at()} named \"tern-spike\", \"t3 pair\" or \"Tern Code (unofficial)\".")
    }

    private fun routes(entry: Entry): Outcome {
        val pairing = book.current("pair") ?: return notPaired()
        val (machine, token) = client(pairing) to pairing.tokens.last()
        val direct = MachineProbe(session.http, machine, token).directEndpoints()
        val link = machine.linkState(token)
        val kinds = direct.map { SafeName.code(it.first).orEmpty() }.distinct().sorted()
        entry.names("direct_kinds", kinds)
        entry.number("direct_plain_http", direct.count { !it.second.startsWith("https:") }.toLong())
        entry.flag("connect_linked", link.linked)
        entry.flag("connect_tunnel_active", link.tunnelActive)
        entry.flag("connect_address", link.tunnelHostname != null)
        link.tunnelHostname?.let {
            entry.hash("connect_address", it)
            session.private(it)
            // Checked before it is stored, shown or used.
            session.keep("tunnel.address", Secret(session.world.tunnelAddress(it)?.toString() ?: throw ConnectFailure("routes", 200, "bad_address")))
        }
        terminal.show("Direct: ${kinds.joinToString().ifEmpty { "none listed" }}.  T3 Connect address: ${if (link.tunnelHostname == null) "none" else "yes"}")
        return Outcome.PASSED
    }

    private fun tunnel(entry: Entry): Outcome {
        val base = session.stored("tunnel.address")?.reveal()?.toHttpUrlOrNull() ?: run {
            terminal.show("This machine has no T3 Connect address, or the step before did not run.")
            return Outcome.SKIPPED
        }
        val link = readLink()
        session.contact(base, "your machine's T3 Connect address")
        pairAt("tunnel", base, link.credential, entry)
        terminal.show("The T3 Connect address accepts an ordinary pairing link.")
        return Outcome.PASSED
    }

    private fun offerAddress() {
        val base = session.stored("tunnel.address")?.reveal()?.toHttpUrlOrNull() ?: return
        if (prompts.choice("Show the T3 Connect address here, to type into the spike app?  y, or Enter for no, q stop:", "y", "") == "y") session.showPrivate("  https://${base.host}")
    }

    private fun recheck(entry: Entry): Outcome =
        if (SLOTS.none { book.current(it) != null }) notPaired() else S2Recheck(session, book, ::client).run(entry)

    private fun revoke(entry: Entry): Outcome {
        val known = book.all()
        if (known.isEmpty() && session.state.sent == 0) return notPaired()
        var failure: ConnectFailure? = null
        for (pairing in known.filter { it.state == Pairing.State.HELD }) {
            try {
                val refused = refused(pairing)
                if (refused) book.ended(pairing, Pairing.State.REVOKED)
                terminal.show("${name(pairing)}: ${if (refused) "revoked" else "still valid, please revoke it in T3"}")
            } catch (e: ConnectFailure) {
                terminal.show("${name(pairing)}: could not be checked (${e.message})")
                failure = failure ?: e
            }
        }
        known.filter(Pairing::unknown).forEach(::leftover)
        for (slot in SLOTS) known.filter { it.slot == slot && it.state != Pairing.State.NOT_ISSUED }.ifEmpty { null }?.let { entry.flag("${slot}_revoked", it.all(Pairing::over)) }
        count(entry)
        failure?.let { throw it }
        return if (book.allOver) Outcome.PASSED else Outcome.FAILED
    }

    /** True only when the same machine refuses each token of the session. A clock or network problem is not a refusal. */
    private fun refused(pairing: Pairing): Boolean {
        val machine = client(pairing)
        for (token in pairing.tokens.reversed()) {
            try {
                book.issued(pairing, machine.renew(token), session.clock.epochSeconds(pairing.base))
                return false
            } catch (e: ConnectFailure) {
                if (e.status != 401 || e.reason != "invalid_credential") throw e
            }
        }
        return true
    }

    private fun clean(entry: Entry): Outcome {
        val confirmed = book.allOver
        entry.flag("revocation_confirmed", confirmed)
        count(entry)
        if (!confirmed) {
            terminal.show("Not confirmed as revoked:")
            book.all().filterNot(Pairing::over).forEach { terminal.show("  ${name(it)}${if (it.unknown) ", a possible leftover" else ""}") }
            BY_HAND.forEach { terminal.show("  $it") }
        }
        val byPhone = session.state.outcomes.any { it.key.startsWith("phone-") && it.value in setOf(Outcome.PASSED, Outcome.FAILED) }
        entry.flag("phone_pairings_by_hand", byPhone)
        if (byPhone) terminal.show("The phone's pairings cannot be checked from here: look in T3 Settings, Sharing & access.")
        terminal.show("If you used t3 pair --tailscale, T3 told you the command that takes the published address down again.")
        terminal.show("If you changed \"Require approval for new devices\", set it back.")
        return Outcome.PASSED
    }

    private fun count(entry: Entry) {
        val known = book.all()
        entry.number("exchanges", maxOf(known.size, session.state.sent).toLong())
        entry.number("revoked", known.count { it.state == Pairing.State.REVOKED }.toLong())
        entry.number("not_issued", known.count { it.state == Pairing.State.NOT_ISSUED }.toLong())
        entry.number("possible_leftovers", known.count(Pairing::unknown).toLong() + maxOf(0, session.state.sent - known.size))
        entry.number("still_held", known.count { it.state == Pairing.State.HELD }.toLong())
    }

    private fun name(pairing: Pairing) = "Pairing ${pairing.number}, ${LABELS[pairing.slot]}, ${pairing.at()}"

    private fun readLink(): PairingLink = prompts.secret("Pairing link:", Prompts.SecretKind.LINK).let { text -> PairingLink.parse(text.reveal()).also { session.private(it.credential.reveal()) } }

    /** Another server at the same address would refuse every token, and that would look like a revocation or an expiry. */
    private fun client(pairing: Pairing): MachineClient {
        // Agreed to when the pairing was made; a new process has to be told again which hosts those are.
        session.http.policy.allow(pairing.base)
        val machine = MachineClient(session.http, session.proofs, pairing.base)
        if (machine.descriptor().id != pairing.machine) throw ConnectFailure("descriptor", 200, "other_machine")
        return machine
    }

    private fun notPaired(): Outcome {
        terminal.show("There is no pairing. Run the pair step first.")
        return Outcome.SKIPPED
    }

    companion object {
        val IDS = listOf("host", "pair", "routes", "tunnel", "phone-pair", "phone-approval", "phone-tailscale", "recheck", "phone-again", "revoke", "clean")
        val SCOPES = listOf("orchestration:read", "relay:read")
        val BY_HAND = listOf("T3 Settings, Sharing & access: revoke every entry of today named \"tern-spike\", \"t3 pair\" or \"Tern Code (unofficial)\", the phone's too.")
        val SLOTS = listOf("pair", "tunnel")
        val LABELS = mapOf("pair" to "the pairing on this PC", "tunnel" to "the pairing at the T3 Connect address")
        private val NUMBERS = listOf("handshake ms", "round trip ms", "thread count")

        /** A bare public host name, HTTPS only, never this PC. */
        fun publicAddress(host: String): HttpUrl? = "https://$host".toHttpUrlOrNull()?.takeIf {
            it.encodedPath == "/" && it.username.isEmpty() && it.password.isEmpty() && it.query == null && it.fragment == null && !it.isLoopback()
        }
    }
}
