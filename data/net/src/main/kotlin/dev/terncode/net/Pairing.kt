// The order of steps is that of T3 Code packages/client-runtime/src/connection/onboarding.ts at 58a4e59 (MIT, see NOTICE).
package dev.terncode.net

import dev.terncode.connect.ConnectFailure
import dev.terncode.connect.DpopProofs
import dev.terncode.connect.PairingLink
import dev.terncode.connect.ProofKey
import dev.terncode.sync.Route
import kotlinx.serialization.json.JsonObject
import okhttp3.Request

/** A machine that let the phone in. [descriptorJson] as it came. */
class Paired(val descriptor: MachineDescriptor, val descriptorJson: String, val route: Route)

/**
 * Direct pairing: asks who is there, then spends the one-time code, with a proof of the phone's key. Blocking:
 * call it off the main thread. When it returns, the token is on the shelf.
 */
class Pairing(private val engine: NetEngine, private val shelf: TokenShelf, key: ProofKey) {
    private val requests = TokenRequests(engine, DpopProofs(key, engine.clock))
    private val http = MachineHttp(engine)

    /** [expected]: only this machine, when a known one is paired again. Throws [ConnectFailure]. */
    fun pair(link: PairingLink, expected: String? = null): Paired {
        engine.client(link.base)
        val step = "descriptor"
        val answer = http.send(step, Request.Builder().url(link.base.at(DESCRIPTOR)).build(), MachineHttp.SMALL, null)
        if (!answer.isOk) throw answer.failure(step)
        val descriptor = descriptor(answer.json(step))
        if (descriptor.protocol.toString() != Flags.PROTOCOL) throw ConnectFailure(step, answer.status, "unsupported_protocol")
        if (expected != null && descriptor.environmentId != expected) throw ConnectFailure(step, answer.status, "other_machine")
        // Nothing of the code was sent before this line.
        val token = requests.exchange(link.base, link.credential, descriptor.renews)
        // A session that runs hears of it, and an old token that comes back late does not take its place.
        engine.tokens.of(descriptor.environmentId).paired { shelf.write(descriptor.environmentId, token.encode()) }
        return Paired(descriptor, answer.body, KnownRoute(link.base.toString()).route)
    }

    internal companion object {
        const val DESCRIPTOR = "/.well-known/t3/environment"

        fun descriptor(json: JsonObject): MachineDescriptor = try {
            MachineDescriptor(json)
        } catch (_: IllegalArgumentException) {
            throw ConnectFailure("descriptor", null, ConnectFailure.NOT_THE_SERVICE)
        }
    }
}
