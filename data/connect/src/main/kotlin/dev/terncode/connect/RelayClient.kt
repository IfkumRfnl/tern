// Requests from pingdotgg/t3code packages/contracts/src/relay.ts and packages/client-runtime/src/relay/managedRelay.ts
// @58a4e59 (MIT, NOTICE).
package dev.terncode.connect

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** One machine of the account. Label and address are the user's own data: shown on screen, never recorded. */
class RelayMachine(val id: String, val label: String, val kind: String, val httpBase: HttpUrl)

/** The one-time credential a machine minted for our key, and where to spend it. */
class MachineGrant(val machineId: String, val httpBase: HttpUrl, val credential: Secret)

/** [unusable]: entries without a usable id or address. They are left out and do not stop the others. */
class RelayMachines(val usable: List<RelayMachine>, val unusable: Int)

class RelayToken(val token: Secret, val scopes: List<String>, val expiresInSeconds: Long, val expiresAtMillis: Long)

/** Where the relay's token outlives the process: encrypted, and useless without the key it is bound to. */
interface RelayTokenStore {
    fun load(): RelayToken?

    fun save(token: RelayToken)
}

class RelayClient(
    private val http: ConnectHttp,
    private val config: ConnectConfig,
    private val proofs: DpopProofs,
    private val store: RelayTokenStore? = null,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    @Volatile
    private var cached: RelayToken? = null
    private var isLoaded = false

    /** The one there is, also of an earlier run of the app. */
    @Synchronized
    private fun known(): RelayToken? {
        if (!isLoaded) {
            isLoaded = true
            if (cached == null) cached = store?.load()
        }
        return cached
    }

    /** One for everybody who asks while it is good. [not]: the relay no longer takes that one. */
    @Synchronized
    private fun current(not: RelayToken?, sessionToken: () -> Secret): RelayToken {
        if (cached === not) cached = null
        return cached?.takeIf { it.expiresAtMillis > nowMillis() + 5_000 } ?: exchange(sessionToken())
    }

    fun machines(sessionToken: Secret): RelayMachines {
        val step = "machines"
        val request = Request.Builder().url(url("v1", "environments")).header("authorization", "Bearer ${sessionToken.reveal()}").build()
        val listed = http.send(step, request).orThrow(step).json(step)["environments"] as? JsonArray ?: throw ConnectFailure(step, null, ConnectFailure.INCOMPLETE, "environments")
        val usable = listed.mapNotNull { (it as? JsonObject)?.let(::machine) }
        return RelayMachines(usable, listed.size - usable.size)
    }

    /** The machine is no longer one of the account: its tunnel goes, and nobody reaches it through T3 Connect. */
    fun unlink(machineId: String, sessionToken: Secret) {
        val step = "unlink"
        http.send(step, Request.Builder().url(url("v1", "client", "environment-links", machineId)).header("authorization", "Bearer ${sessionToken.reveal()}").delete().build()).orThrow(step)
    }

    /** RFC 8693 exchange, bound to our key. `client_id` is a closed list (plan 4.4.8). */
    fun exchange(sessionToken: Secret): RelayToken {
        val step = "exchange"
        val url = url("v1", "client", "dpop-token")
        val reply = proven(step, { Request.Builder().url(url).header("dpop", proofs.create("POST", url).reveal()).post(
            FormBody.Builder()
                .add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
                .add("subject_token", sessionToken.reveal())
                .add("subject_token_type", "urn:ietf:params:oauth:token-type:jwt")
                .add("requested_token_type", "urn:ietf:params:oauth:token-type:access_token")
                .add("resource", config.relayIssuer)
                .add("scope", SCOPES.joinToString(" "))
                .add("client_id", CLIENT_ID)
                .build()).build() })
        val json = reply.orThrow(step).json(step)
        val granted = json.string("scope").orEmpty().split(" ")
        if (json.string("token_type") != "DPoP") throw ConnectFailure(step, reply.status, "unexpected_answer", "token_type")
        if (granted.toSet() != SCOPES.toSet()) throw ConnectFailure(step, reply.status, "unexpected_answer", "scope")
        val lifetime = json.number("expires_in")?.takeIf { it > 0 } ?: throw ConnectFailure(step, reply.status, "unexpected_answer", "expires_in")
        val token = http.secret(json.string("access_token") ?: throw ConnectFailure(step, reply.status, "unexpected_answer", "access_token"))
        return RelayToken(token, granted.map(SafeName::scope), lifetime, nowMillis() + lifetime * 1000).also {
            cached = it
            store?.save(it)
        }
    }

    /**
     * Asks the relay to have [machine] mint a credential for our key. A cached relay token the relay no longer
     * accepts is dropped and exchanged anew, once.
     */
    fun connect(machine: RelayMachine, deviceId: String, sessionToken: () -> Secret): MachineGrant {
        val known = known()
        val used = current(null, sessionToken)
        val first = connectOnce(machine, deviceId, used)
        // One that was just issued is not asked for again.
        if (first.ok || used !== known) return grant(machine, first)
        val failure = first.failure("connect")
        if (failure.reason != "invalid_bearer") throw failure
        return grant(machine, connectOnce(machine, deviceId, current(used, sessionToken)))
    }

    private fun connectOnce(machine: RelayMachine, deviceId: String, relay: RelayToken): Reply {
        val url = url("v1", "environments", machine.id, "connect")
        val body = buildJsonObject { put("deviceId", deviceId); put("clientKeyThumbprint", proofs.thumbprint) }.toString()
        return proven("connect", {
            Request.Builder().url(url).header("authorization", "DPoP ${relay.token.reveal()}")
                .header("dpop", proofs.create("POST", url, relay.token).reveal())
                .post(body.toRequestBody("application/json".toMediaType())).build()
        })
    }

    private fun grant(machine: RelayMachine, reply: Reply): MachineGrant {
        val step = "connect"
        val json = reply.orThrow(step).json(step)
        if (json.string("environmentId") != machine.id) throw ConnectFailure(step, reply.status, "unexpected_answer", "other_machine")
        val base = endpoint(json) ?: throw ConnectFailure(step, null, "host_not_allowed", "machine_address")
        val credential = http.secret(json.string("credential") ?: throw ConnectFailure(step, reply.status, "unexpected_answer", "credential"))
        return MachineGrant(machine.id, base, credential)
    }

    /** Sends a request with a proof. If the proof's time was refused and the answer taught us the clock, once more. */
    private fun proven(step: String, request: () -> Request): Reply {
        val reply = http.send(step, request())
        return if (reply.status == 401 && reply.clockMoved && reply.failure(step).isClockProblem) http.send(step, request()) else reply
    }

    private fun machine(json: JsonObject): RelayMachine? {
        val id = json.string("environmentId")?.takeIf(MACHINE_ID::matches) ?: return null
        return RelayMachine(id, json.string("label").orEmpty(), SafeName.code(json.obj("endpoint")?.string("providerKind")) ?: "none", endpoint(json) ?: return null)
    }

    private fun endpoint(json: JsonObject): HttpUrl? = machineAddress(json.obj("endpoint")?.string("httpBaseUrl"), config.isLoopback)

    private fun url(vararg segments: String): HttpUrl = config.relayUrl.newBuilder().apply { segments.forEach(::addPathSegment) }.build()

    companion object {
        const val CLIENT_ID = "t3-mobile"
        val SCOPES = listOf("environment:connect", "environment:status")

        /** HTTPS, an origin only, and never this PC, unless the relay itself is a fake on this PC. */
        internal fun machineAddress(text: String?, relayOnLoopback: Boolean): HttpUrl? =
            runCatching { ConnectConfig.secureOrigin(text!!) }.getOrNull()?.takeIf { it.isLoopback() == relayOnLoopback }

        private val MACHINE_ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}
