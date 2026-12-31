// Response shapes from clerk/clerk-android @2e96bde (MIT), read as documentation.
package dev.terncode.connect.fake

import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList

/** A Frontend API on loopback with one synthetic account. Knobs choose what it asks for and how it refuses. */
class FakeClerk : MiniServer() {
    val email = "synthetic.person@example.invalid"
    var password = "synthetic-pass-41f7c2"
    val emailCode = "424242"
    val totp = "135790"
    val backupCode = "backup-synthetic-9d"

    var firstFactors = listOf("email_code", "password")
    var secondFactors = emptyList<String>()

    /** `needs_second_factor`, `needs_client_trust`, or any other status to send after a right first factor. */
    var afterFirst = "complete"
    var refuseAll: Answer? = null
    var refuseAttempt: Answer? = null
    var nativeApi = true
    var environmentBody: String? = null
    var signInBody: String? = null
    var audience = "t3-code-relay"
    var templateExists = true

    /** Some servers may not return a client for a bare GET. */
    var clientOnGet = true

    /** What a device token that is no longer the current one is answered with. It is never good for anything. */
    enum class Stale { REFUSED, NULL, FRESH }
    var stale = Stale.FRESH

    /** Every second answer gives a new device token and ends the one before. */
    var rotating = true

    /** Clerk sends the client along with the answers of the sign-in and session calls. */
    var sendsClient = true

    /** Client id to its one good device token. */
    private val clients = LinkedHashMap<String, String>()
    private val owners = HashMap<String, String>()

    /** No device token that was given out is good any more; the sessions stay. */
    fun forgetDevices() = clients.keys.toList().forEach { clients[it] = device() }

    /** Session id to status. A session put in here by a test belongs to the first client. */
    val sessions = java.util.concurrent.ConcurrentSkipListMap<String, String>()
    val sessionAlive get() = sessions.values.any { it == "active" }
    val issued = CopyOnWriteArrayList<String>()

    /** A session token to the session it was made from. */
    val sessionOf = java.util.concurrent.ConcurrentHashMap<String, String>()

    val publishableKey: String get() = "pk_test_" + Base64.getEncoder().encodeToString("127.0.0.1:$port$".toByteArray())
    private var answers = 0
    private var devices = 0

    init { handler = ::answer }

    /** One at a time, as the real one answers for one client. What a test wraps around [handler] may wait. */
    @Synchronized
    private fun answer(r: Seen): Answer {
        refuseAll?.let { return it }
        if (r.query["_is_native"] != "true") return error(400, "not_native")
        if (r.path == "/v1/environment") return Answer(200, environmentBody ?: environment())
        if (r.path == "/v1/client" && !clientOnGet) return Answer(200, NO_CLIENT)
        val token = r.header("authorization")
        val known = clients.entries.firstOrNull { it.value == token }?.key
        if (known == null) {
            if (r.path != "/v1/client" && r.path != "/v1/client/sign_ins") return error(401, "authentication_invalid")
            if (token != null && stale == Stale.REFUSED) return error(401, "authentication_invalid")
            if (token != null && stale == Stale.NULL && r.path == "/v1/client") return Answer(200, NO_CLIENT)
        }
        val client = known ?: "client_${clients.size + 1}".also { clients[it] = device() }
        val answer = route(r, client)
        if (rotating && known != null && ++answers % 2 == 0) clients[client] = device()
        return Answer(answer.status, answer.body, answer.headers + ("authorization" to clients.getValue(client)))
    }

    private fun route(r: Seen, client: String): Answer = when {
        r.path == "/v1/client" -> Answer(200, """{"response":${json(client)},"client":null}""")
        r.path == "/v1/client/sign_ins" -> if (r.form["identifier"] == email) signIn("needs_first_factor", client) else error(422, "form_identifier_not_found")
        r.path.endsWith("/prepare_first_factor") || r.path.endsWith("/prepare_second_factor") ->
            if (r.form["strategy"] == "email_code" && r.form["email_address_id"] == "idn_1") signIn("needs_first_factor", client) else error(422, "form_param_invalid")
        r.path.endsWith("/attempt_first_factor") -> attemptFirst(r, client)
        r.path.endsWith("/attempt_second_factor") -> attemptSecond(r, client)
        r.path.matches(Regex("/v1/client/sessions/sess_\\d+/tokens/t3-relay")) -> token(session(r), client)
        r.path.matches(Regex("/v1/client/sessions/sess_\\d+/tokens")) -> proof(session(r), client)
        r.path.matches(Regex("/v1/client/sessions/sess_\\d+/remove")) -> remove(session(r), client)
        else -> error(404, "resource_not_found")
    }

    private fun json(client: String) = sessions.filterKeys { owner(it) == client }.entries.joinToString(",", """{"id":"$client","sessions":[""", "]}") { (id, status) -> """{"id":"$id","status":"$status"}""" }

    private fun owner(session: String) = owners[session] ?: "client_1"

    private fun along(client: String) = if (sendsClient) json(client) else "null"

    private fun session(r: Seen) = r.path.split('/')[4]

    private fun remove(id: String, client: String): Answer {
        if (sessions[id] != "active" || owner(id) != client) return error(404, "session_not_found")
        sessions[id] = "removed"
        return Answer(200, """{"response":{"id":"$id","status":"removed"},"client":${along(client)}}""")
    }

    private fun attemptFirst(r: Seen, client: String): Answer {
        refuseAttempt?.let { return it }
        val right = if (r.form["strategy"] == "password") r.form["password"] == password else r.form["code"] == emailCode
        if (!right) return error(422, if (r.form["strategy"] == "password") "form_password_incorrect" else "form_code_incorrect")
        return signIn(afterFirst, client)
    }

    private fun attemptSecond(r: Seen, client: String): Answer {
        val right = when (r.form["strategy"]) { "totp" -> totp; "email_code" -> emailCode; "backup_code" -> backupCode; else -> null } == r.form["code"]
        return if (right) signIn("complete", client) else error(422, "form_code_incorrect")
    }

    private fun token(id: String, client: String): Answer {
        if (!templateExists || owner(id) != client) return error(404, "resource_not_found")
        if (sessions[id] != "active") return error(401, "session_removed")
        return Answer(200, """{"object":"token","jwt":"${jwt(audience, id)}"}""")
    }

    /** Plain session tokens: they say who is signed in, and the relay takes none. */
    val proofs = CopyOnWriteArrayList<String>()

    private fun proof(id: String, client: String): Answer {
        if (owner(id) != client) return error(404, "resource_not_found")
        if (sessions[id] != "active") return error(401, "session_removed")
        val token = jwt("", id)
        issued.remove(token)
        proofs.add(token)
        return Answer(200, """{"object":"token","jwt":"$token"}""")
    }

    fun jwt(aud: String, session: String = "sess_1"): String {
        fun part(text: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray())
        val token = "${part("""{"alg":"RS256","typ":"JWT"}""")}.${part("""{"aud":"$aud","sub":"user_synthetic","iat":${now()},"exp":${now() + 60},"iss":"fake","sid":"$session","n":${issued.size}}""")}.c2lnbmF0dXJlLXN5bnRoZXRpYw"
        issued.add(token)
        sessionOf[token] = session
        return token
    }

    private fun device(): String = "device-token-synthetic-${devices++}".also { issued.add(it) }

    private fun signIn(status: String, client: String): Answer {
        signInBody?.let { return Answer(200, it) }
        val session = if (status == "complete") "\"${"sess_${sessions.size + 1}".also { sessions[it] = "active"; owners[it] = client }}\"" else "null"
        return Answer(200, """{"response":{"id":"sia_1","status":"$status","supported_first_factors":${factors(firstFactors)},""" +
            """"supported_second_factors":${factors(secondFactors)},"created_session_id":$session,"user_data":{"first_name":"Synthetic"}},"client":${along(client)}}""")
    }

    private fun factors(names: List<String>) = names.joinToString(",", "[", "]") {
        if (it == "email_code") """{"strategy":"email_code","email_address_id":"idn_1","safe_identifier":"s***@example.invalid"}""" else """{"strategy":"$it"}"""
    }

    private fun environment() = """{"auth_config":{"single_session_mode":true,"native_settings":{"api_enabled":$nativeApi}},"display_config":{},
        "user_settings":{"attributes":{"email_address":{"enabled":true,"used_for_first_factor":true,"first_factors":["email_code"],"used_for_second_factor":false,"second_factors":[]},
        "password":{"enabled":true,"used_for_first_factor":true,"first_factors":["password"],"used_for_second_factor":false,"second_factors":[]},
        "passkey":{"enabled":true,"used_for_first_factor":true,"first_factors":["passkey"],"used_for_second_factor":false,"second_factors":[]},
        "authenticator_app":{"enabled":true,"used_for_first_factor":false,"first_factors":[],"used_for_second_factor":true,"second_factors":["totp"]},
        "phone_number":{"enabled":false,"used_for_first_factor":true,"first_factors":["phone_code"]}},
        "social":{"oauth_github":{"enabled":true},"oauth_apple":{"enabled":false}},"sign_up":{"captcha_enabled":true}}}"""

    companion object {
        private const val NO_CLIENT = """{"response":null,"client":null}"""

        fun error(status: Int, code: String, headers: Map<String, String> = emptyMap()) =
            Answer(status, """{"errors":[{"code":"$code","message":"m","long_message":"l"}],"clerk_trace_id":"0123456789abcdef0123456789abcdef"}""", headers)
    }
}
