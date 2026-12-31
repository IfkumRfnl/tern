// Requests from pingdotgg/t3code packages/client-runtime/src/authorization/remote.ts and packages/contracts/src/environmentHttp.ts
// @58a4e59 (MIT, NOTICE).
package dev.terncode.connect

import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class MachineDescriptor(json: JsonObject) {
    val id: String? = json.string("environmentId")
    val protocol: Long? = json.number("orchestrationProtocolVersion")
    val serverVersion: String = json.string("serverVersion")?.takeIf { it.matches(Regex("[0-9A-Za-z.+-]{1,40}")) } ?: SafeName.UNRECOGNISED
    val renews: Boolean = json.obj("capabilities")?.flag("accessTokenRenewal") == true

    /** While T3 Connect is out, the machine itself gives a T3 Connect session its next token (T3 d162d2b47b). */
    val renewsConnect: Boolean = json.obj("capabilities")?.flag("connectSessionRenewal") == true
}

/** What a machine said of itself a moment ago: [MachineDescriptor.renewsConnect]. */
class ProvenMachine(val renewsConnect: Boolean)

class MachineToken(val token: Secret, val type: String, val scopes: List<String>, val expiresInSeconds: Long)

class MachineSession(json: JsonObject) {
    val authenticated = json.flag("authenticated") == true
    val policy: String? = SafeName.code(json.obj("auth")?.string("policy")?.replace('-', '_'))
    val bootstrapMethods: List<String> = json.obj("auth")?.strings("bootstrapMethods").orEmpty().map { SafeName.code(it.replace('-', '_'))!! }
    val method: String? = SafeName.code(json.string("sessionMethod")?.replace('-', '_'))
}

/** `tunnelHostname` is the user's own address: shown when they ask for it, never recorded. */
class LinkState(json: JsonObject) {
    val linked = json.flag("linked") == true
    val tunnelActive = json.flag("managedTunnelActive") == true
    val tunnelHostname: String? = json.string("tunnelHostname")
}

/** One machine: descriptor, token exchange and renewal, socket ticket. All with proofs of our key. */
class MachineClient(private val http: ConnectHttp, private val proofs: DpopProofs, val base: HttpUrl) {
    fun descriptor(): MachineDescriptor {
        val step = "descriptor"
        return MachineDescriptor(http.send(step, Request.Builder().url(url("/.well-known/t3/environment")).build()).orThrow(step).json(step))
    }

    /**
     * Spends a one-time credential. [scopes] null asks for everything the credential grants, as the official client does.
     * [signIn]: the account's sign-in on this phone, which alone can renew the session while T3 Connect is out.
     */
    fun exchange(credential: Secret, scopes: List<String>? = null, signIn: String? = null): MachineToken =
        token("machine token", credential, "urn:t3:params:oauth:token-type:environment-bootstrap", scopes, signIn?.let { "account_session" to it })

    /** A pairing made with our key renews at the machine, also after its token expired. No scopes may be sent. */
    fun renew(current: Secret): MachineToken = token("renewal", current, ACCESS_TOKEN, null)

    /** The next token of a T3 Connect session while T3 Connect is out. [proof]: that the sign-in it came from is live; it goes only over HTTPS. */
    fun renewConnect(current: Secret, proof: Secret): MachineToken = token("renewal", current, ACCESS_TOKEN, null, "account_token" to proof.reveal())

    fun session(token: Secret): MachineSession = MachineSession(get("session", "/api/auth/session", token))

    fun linkState(token: Secret): LinkState = LinkState(get("link state", "/api/connect/link-state", token))

    /**
     * The socket address. A ticket made for a key-bound session is bound to the key too, so the upgrade carries its
     * own proof, over the ticket, in the query. The result holds credentials: it must not be printed.
     */
    fun socketUrl(token: Secret): HttpUrl {
        val step = "socket ticket"
        val ticketUrl = url("/api/auth/websocket-ticket/rpc")
        val reply = proven(step) { authorized(ticketUrl, "POST", token).post(ByteArray(0).toRequestBody()).build() }
        val ticket = http.secret(reply.orThrow(step).json(step).string("ticket") ?: throw ConnectFailure(step, reply.status, "unexpected_answer", "ticket"))
        val socket = url("/ws")
        return socket.newBuilder()
            .addQueryParameter("wsTicket", ticket.reveal())
            .addQueryParameter("dpop", proofs.create("GET", socket, ticket).reveal())
            .addQueryParameter("clientSurface", "mobile")
            .addQueryParameter("clientAppVersion", "tern-0.0.1")
            .addQueryParameter("clientDeviceType", "phone")
            .addQueryParameter("clientOs", http.identity.os)
            .addQueryParameter("orchestrationProtocol", "2")
            .addQueryParameter("clientCapabilities", "settingsSecretReferences,httpUsageLimitSources")
            .addQueryParameter("frameParts", "1")
            .build()
    }

    private fun token(step: String, subject: Secret, type: String, scopes: List<String>?, account: Pair<String, String>? = null): MachineToken {
        val url = url("/oauth/token")
        val reply = proven(step) {
            val form = FormBody.Builder()
                .add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange")
                .add("subject_token", subject.reveal())
                .add("subject_token_type", type)
                .add("requested_token_type", ACCESS_TOKEN)
            if (scopes != null) form.add("scope", scopes.joinToString(" "))
            if (account != null) form.add(account.first, account.second)
            if (type != ACCESS_TOKEN || account != null) {
                form.add("client_label", http.identity.clientLabel).add("client_device_type", http.identity.deviceType).add("client_os", http.identity.os)
            }
            Request.Builder().url(url).header("dpop", proofs.create("POST", url).reveal()).post(form.build()).build()
        }
        val json = reply.orThrow(step).json(step)
        val tokenType = json.string("token_type")
        // A token that is not bound to our key would be usable by whoever sees it.
        if (tokenType != "DPoP") throw ConnectFailure(step, reply.status, "unexpected_answer", "token_type")
        val issued = http.secret(json.string("access_token") ?: throw ConnectFailure(step, reply.status, "unexpected_answer", "access_token"))
        return MachineToken(issued, tokenType, json.string("scope").orEmpty().split(" ").filter(String::isNotEmpty).map(SafeName::scope), json.number("expires_in") ?: 0)
    }

    private fun get(step: String, path: String, token: Secret): JsonObject =
        proven(step) { authorized(url(path), "GET", token).build() }.orThrow(step).json(step)

    private fun authorized(url: HttpUrl, method: String, token: Secret) = Request.Builder().url(url)
        .header("authorization", "DPoP ${token.reveal()}").header("dpop", proofs.create(method, url, token).reveal())

    /** As in [RelayClient]: one repeat, only when the proof's time was refused and the clock was learned. */
    private fun proven(step: String, request: () -> Request): Reply {
        val reply = http.send(step, request())
        return if (reply.status == 401 && reply.clockMoved && reply.failure(step).isClockProblem) http.send(step, request()) else reply
    }

    private fun url(path: String): HttpUrl = requireNotNull(base.resolve(path))

    private companion object { const val ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token" }
}
