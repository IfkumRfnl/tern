// Paths, headers and the device token rule from clerk/clerk-android @2e96bde (MIT), read as documentation; no code copied.
package dev.terncode.connect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.FormBody
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * The part of Clerk's Frontend API a sign-in needs, on the one host the publishable key names.
 * [onDeviceToken] is called each time Clerk issues or rotates the device token. [clientId] is the Clerk client that
 * token signed in; [onClientId] is called when a sign-in call names it. A token Clerk no longer knows is answered with
 * no client or a fresh one, and neither says anything about the sessions of the old one.
 */
class ClerkClient(
    private val http: ConnectHttp,
    private val config: ConnectConfig,
    private var deviceToken: Secret?,
    private val clientId: () -> String? = { null },
    private val onClientId: (String) -> Unit = {},
    private val onDeviceToken: (Secret) -> Unit,
) {
    val hasDeviceToken get() = deviceToken != null

    /** Did the last sign-in call say which client it belongs to? */
    var clientNamed = false; private set

    /** When a reply's device token takes the place of the one held. */
    private enum class Adopt { SIGN_IN, ALWAYS, SAME_CLIENT }

    /** No account, no token: what the instance offers. */
    fun environment(): ClerkEnvironment {
        val step = "environment"
        return ClerkEnvironment(http.send(step, request("environment").build()).orThrow(step).json(step))
    }

    fun createClient() {
        call("client", "client", null, Adopt.SIGN_IN)
    }

    /**
     * The sessions of the signed-in client that have not ended. Null when the answer is about no client or another
     * one: that proves nothing. Fails rather than guess when the answer does not say.
     */
    fun liveSessions(): List<String>? {
        val step = "client sessions"
        val json = call(step, "client", null, Adopt.SAME_CLIENT)
        if (json["response"] == JsonNull) return null
        val client = json.obj("response")
        val id = client?.string("id")?.takeIf(SignIn.ID::matches) ?: throw ConnectFailure(step, null, ConnectFailure.INCOMPLETE, "client_id")
        if (id != clientId()) return null
        val listed = client["sessions"] as? JsonArray ?: throw ConnectFailure(step, null, ConnectFailure.INCOMPLETE, "sessions")
        return listed.map { it as? JsonObject ?: throw ConnectFailure(step, null, ConnectFailure.INCOMPLETE, "session") }
            .filter { it.string("status") !in ENDED }
            .map { it.string("id")?.takeIf(SignIn.ID::matches) ?: throw ConnectFailure(step, null, ConnectFailure.INCOMPLETE, "session_id") }
    }

    fun start(email: String): SignIn = signIn("sign-in", "client/sign_ins", "identifier" to email)

    fun prepareFirst(signIn: SignIn, factor: ClerkFactor): SignIn =
        signIn("first factor", "client/sign_ins/${signIn.id}/prepare_first_factor", "strategy" to factor.strategy,
            "email_address_id" to checkNotNull(factor.emailAddressId))

    fun attemptFirst(signIn: SignIn, strategy: String, answer: Secret): SignIn =
        signIn("first factor", "client/sign_ins/${signIn.id}/attempt_first_factor", "strategy" to strategy,
            (if (strategy == "password") "password" else "code") to answer.reveal())

    fun prepareSecond(signIn: SignIn, factor: ClerkFactor): SignIn =
        signIn("second factor", "client/sign_ins/${signIn.id}/prepare_second_factor", "strategy" to factor.strategy,
            "email_address_id" to checkNotNull(factor.emailAddressId))

    fun attemptSecond(signIn: SignIn, strategy: String, answer: Secret): SignIn =
        signIn("second factor", "client/sign_ins/${signIn.id}/attempt_second_factor", "strategy" to strategy, "code" to answer.reveal())

    /** A short-lived session token from T3's template, the one the relay accepts. */
    fun sessionToken(sessionId: String): Secret {
        val step = "session token"
        val json = call(step, "client/sessions/${id(sessionId)}/tokens/${config.jwtTemplate}", EMPTY, Adopt.ALWAYS)
        return http.secret(json.string("jwt") ?: throw ConnectFailure(step, null, "unexpected_answer", "jwt"))
    }

    /** Says that this sign-in is live and nothing more: the relay refuses it, so a machine may see it. Never the one of [sessionToken] there. */
    fun signInProof(sessionId: String): Secret {
        val step = "sign-in proof"
        val json = call(step, "client/sessions/${id(sessionId)}/tokens", EMPTY, Adopt.ALWAYS)
        return http.secret(json.string("jwt") ?: throw ConnectFailure(step, null, "unexpected_answer", "jwt"))
    }

    fun removeSession(sessionId: String) {
        call("sign out", "client/sessions/${id(sessionId)}/remove", EMPTY, Adopt.SAME_CLIENT)
    }

    private fun signIn(step: String, path: String, vararg fields: Pair<String, String>): SignIn {
        val form = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        val json = call(step, path, form, Adopt.SIGN_IN)
        return SignIn(json.obj("response") ?: throw ConnectFailure(step, null, "unexpected_answer", "response"))
    }

    /** Issued, and not yet where it outlives this object: it is not used before. */
    private var unkept: Secret? = null

    private fun keep() {
        val issued = unkept ?: return
        onDeviceToken(issued)
        deviceToken = issued
        unkept = null
    }

    private fun call(step: String, path: String, body: RequestBody?, adopt: Adopt): JsonObject {
        keep()
        val request = request(path)
        deviceToken?.let { request.header("authorization", it.reveal()) }
        if (body != null) request.post(body)
        val reply = http.send(step, request.build())
        val named = clientIn(reply, isClient = path == "client")
        val isSame = named != null && named == clientId()
        // Clerk rotates on a wrong code too, and may not name its client then: its own error by name is as good as an answer, from no other client.
        val isOwn = reply.ok || isSame || named == null && reply.failure(step).refused
        if (adopt == Adopt.SIGN_IN && isOwn) {
            clientNamed = named != null
            if (named != null && !isSame) onClientId(named)
        }
        // Clerk returns the current device token in the same header. Anything on the way can answer with a failure: that is not taken.
        val issued = reply.header("authorization")?.takeIf { it.isNotBlank() }?.let(http::secret)
        if (issued != null && issued != deviceToken && (isSame || isOwn && adopt != Adopt.SAME_CLIENT)) {
            unkept = issued
            keep()
        }
        return reply.orThrow(step).json(step)
    }

    /** The client itself, or the one Clerk sends along with another answer. */
    private fun clientIn(reply: Reply, isClient: Boolean): String? {
        val json = runCatching { Json.parseToJsonElement(reply.body) }.getOrNull() as? JsonObject ?: return null
        return json.obj(if (isClient) "response" else "client")?.string("id")?.takeIf(SignIn.ID::matches)
    }

    private fun request(path: String): Request.Builder {
        val url = config.clerkUrl.newBuilder().addPathSegment("v1").addPathSegments(path).addQueryParameter("_is_native", "true").build()
        return Request.Builder().url(url).header("clerk-api-version", API_VERSION).header("x-mobile", "1")
    }

    private fun id(text: String) = text.also { require(SignIn.ID.matches(it)) { "session id" } }

    companion object {
        /** The dated API version this client was written against. */
        const val API_VERSION = "2026-11-18"
        private val ENDED = setOf("removed", "ended", "expired", "revoked", "replaced")
        private val EMPTY = ByteArray(0).toRequestBody()
    }
}
