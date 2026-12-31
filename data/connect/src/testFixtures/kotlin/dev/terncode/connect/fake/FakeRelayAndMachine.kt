// Rules and error shapes from pingdotgg/t3code infra/relay/src/http/Api.ts, auth/RelayTokens.ts, and
// apps/server/src/auth/{http,EnvironmentAuth,SessionStore}.ts @58a4e59 (MIT, NOTICE), read as documentation.
package dev.terncode.connect.fake

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

private const val TRACE = "00112233445566778899aabbccddeeff"
private const val EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange"
private const val ACCESS = "urn:ietf:params:oauth:token-type:access_token"

/** T3's relay on loopback: it trusts tokens [clerk] issued for the relay's audience, and proofs. */
class FakeRelay(private val clerk: FakeClerk, private val machine: FakeMachine) : MiniServer() {
    private val proofs = ProofChecker(::now)
    private val tokens = ConcurrentHashMap<String, String>()
    var extraMachine: String? = null
    var machineAddress: String? = null
    var listed = true
    var refuseConnect: Answer? = null
    var refuseExchange: Answer? = null
    val issued = CopyOnWriteArrayList<String>()

    /** More machines of the account, next to the first. */
    var others = emptyList<FakeMachine>()

    /** A relay token to the Clerk session whose token was exchanged for it. */
    val sessionOf = ConcurrentHashMap<String, String>()

    init { handler = ::answer }

    fun forgetTokens() = tokens.clear()

    private fun answer(r: Seen): Answer = when {
        r.method == "GET" && r.path == "/v1/environments" -> machines(r)
        r.method == "POST" && r.path == "/v1/client/dpop-token" -> exchange(r)
        r.method == "POST" && named(r) != null -> connect(r, named(r)!!)
        else -> Answer(404, "{}")
    }

    private fun named(r: Seen) = (listOf(machine) + others).find { r.path == "/v1/environments/${it.id}/connect" }

    private fun address(m: FakeMachine) = machineAddress.takeIf { m === machine } ?: m.origin

    private fun machines(r: Seen): Answer {
        if (!clerkToken(r.header("authorization")?.removePrefix("Bearer "))) return invalid("invalid_bearer")
        val all = (listOfNotNull(machine.takeIf { listed }) + others).map { """{"environmentId":"${it.id}","label":"Synthetic PC","linkedAt":"2026-01-01T00:00:00Z","endpoint":{"httpBaseUrl":"${address(it)}","wsBaseUrl":"ws://127.0.0.1:${it.port}","providerKind":"cloudflare_tunnel"}}""" }
        return Answer(200, """{"environments":[${(all + listOfNotNull(extraMachine)).joinToString(",")}]}""")
    }

    private fun exchange(r: Seen): Answer {
        refuseExchange?.let { return it }
        val f = r.form
        val expected = mapOf("grant_type" to EXCHANGE, "subject_token_type" to "urn:ietf:params:oauth:token-type:jwt", "requested_token_type" to ACCESS, "resource" to origin)
        if (expected.any { f[it.key] != it.value } || f["client_id"] !in setOf("t3-mobile", "t3-web")) return invalid("invalid_dpop")
        if (!clerkToken(f["subject_token"])) return invalid("invalid_bearer")
        val proof = proofs.check(r.header("dpop"), "POST", origin + r.path)
        if (proof.failure != null) return invalid("invalid_dpop", proof.failure)
        val token = "relay-token-synthetic-${UUID.randomUUID()}"
        tokens[token] = proof.thumbprint
        clerk.sessionOf[f["subject_token"]]?.let { sessionOf[token] = it }
        issued.add(token)
        return Answer(200, """{"access_token":"$token","issued_token_type":"$ACCESS","token_type":"DPoP","expires_in":1800,"scope":"${f["scope"]}"}""")
    }

    private fun connect(r: Seen, machine: FakeMachine): Answer {
        refuseConnect?.let { return it }
        val token = r.header("authorization")?.takeIf { it.startsWith("DPoP ") }?.removePrefix("DPoP ")
        val key = token?.let(tokens::get) ?: return invalid("invalid_bearer")
        if ("\"clientKeyThumbprint\":\"$key\"" !in r.body) return invalid("invalid_dpop")
        val proof = proofs.check(r.header("dpop"), "POST", origin + r.path, token, key)
        if (proof.failure != null) return invalid("invalid_dpop", proof.failure)
        return Answer(200, """{"environmentId":"${machine.id}","endpoint":{"httpBaseUrl":"${address(machine)}","wsBaseUrl":"x","providerKind":"cloudflare_tunnel"},"credential":"${machine.mint(key)}","expiresAt":"2026-01-01T00:00:00Z"}""")
    }

    private fun clerkToken(token: String?) = token != null && token in clerk.issued && clerk.audience == "t3-code-relay"

    private fun invalid(reason: String, dpop: String? = null) =
        Answer(401, """{"_tag":"RelayAuthInvalidError","code":"auth_invalid","reason":"$reason"${dpop?.let { ",\"dpopFailureReason\":\"$it\"" }.orEmpty()},"traceId":"$TRACE"}""")
}

/** One T3 server on loopback: pairing codes, relay credentials, device approval, renewal, tickets and a socket. */
class FakeMachine(val id: String = "env-synthetic-1") : MiniServer() {
    private val proofs = ProofChecker(::now)
    private val credentials = ConcurrentHashMap<String, String>()

    /** A row in T3's session list. A renewal gives another token of the same session; the older ones still renew it. */
    class Session(val key: String, val scope: String, val renews: Boolean, val signIn: String? = null) {
        @Volatile var revoked = false
    }

    private class Token(val session: Session, val expires: Long)

    private val tokens = ConcurrentHashMap<String, Token>()
    val sessions = java.util.concurrent.CopyOnWriteArrayList<Session>()
    private val tickets = ConcurrentHashMap<String, String>()

    /** `requireConnectDeviceApproval` on the host. It concerns relay credentials only, never pairing codes. */
    var approvalRequired = false
    var reportedId = id
    var threads = 3
    var tunnelHostname: String? = "synthetic-tunnel-host.example.invalid"
    var tokenType = "DPoP"
    var lifetime = 3600L
    /** `connectSessionRenewal`: the sign-in a plain Clerk token stands for, if it is live. Null: a machine that does not know it. */
    var renewsConnect: ((String) -> String?)? = null

    /** What this machine finds when it asks T3 Connect for itself. */
    var findsRelayOut = false
    var directEndpoints = """{"kind":"lan","httpBaseUrl":"http://192.168.77.5:3773"},{"kind":"tailnet","httpBaseUrl":"https://synthetic-pc.tailnet.ts.net"}"""
    var revoked = false
        set(value) { field = value; if (value) sessions.forEach { it.revoked = true } }
    val issued = CopyOnWriteArrayList<String>()

    /** Frames the socket sends before each answer. */
    var unasked = emptyList<String>()

    init { handler = ::answer }

    fun mint(thumbprint: String): String = "relay-credential-${UUID.randomUUID()}".also { credentials[it] = thumbprint; issued.add(it) }

    fun pairingCode(): String = "PAIR${UUID.randomUUID().toString().take(8).uppercase()}".also { credentials[it] = ""; issued.add(it) }

    private fun answer(r: Seen): Answer = when (r.path) {
        "/.well-known/t3/environment" -> Answer(200, """{"environmentId":"$reportedId","label":"Synthetic PC","serverVersion":"0.1.14-fake","orchestrationProtocolVersion":2,"capabilities":{"accessTokenRenewal":true,"connectSessionRenewal":${renewsConnect != null}}}""")
        "/oauth/token" -> token(r)
        // Like T3, this one answers 200 whether the token is good or not.
        "/api/auth/session" -> Answer(200, """{"authenticated":${authorized(r) { Answer(200, "") }.status == 200},"auth":{"policy":"loopback-browser","bootstrapMethods":["one-time-token"]},"sessionMethod":"dpop-access-token"}""")
        "/api/connect/link-state" -> authorized(r) { Answer(200, """{"linked":true,"cloudUserId":"user_synthetic","managedTunnelActive":true${tunnelHostname?.let { ",\"tunnelHostname\":\"$it\"" }.orEmpty()}}""") }
        "/api/auth/websocket-ticket/rpc" -> authorized(r) { token -> Answer(200, """{"ticket":"${ticket(token)}","expiresAt":"2026-01-01T00:00:00Z"}""") }
        "/ws" -> upgrade(r)
        else -> Answer(404, "{}")
    }

    private fun token(r: Seen): Answer {
        val proof = r.header("dpop")?.let { proofs.check(it, "POST", origin + r.path) } ?: return invalid("invalid_credential")
        if (proof.failure != null) return invalid("invalid_credential", proof.failure)
        val subject = r.form["subject_token"].orEmpty()
        if (r.form["subject_token_type"] == ACCESS) {
            val session = tokens[subject]?.session
            r.form["account_token"]?.let { live ->
                val mayRenew = session != null && !session.revoked && session.key == proof.thumbprint && session.signIn != null && findsRelayOut
                return if (mayRenew && renewsConnect?.invoke(live) == session!!.signIn) issue(Session(session.key, session.scope, false, session.signIn).also { sessions.add(it) }) else invalid("invalid_credential")
            }
            if (session == null || session.revoked || session.key != proof.thumbprint || !session.renews || r.form["scope"] != null) return invalid("invalid_credential")
            return issue(session)
        }
        val bound = credentials[subject] ?: return invalid("invalid_credential")
        if (bound != "" && bound != proof.thumbprint) return invalid("invalid_credential", "key_mismatch")
        if (bound != "" && approvalRequired) return Answer(403, """{"_tag":"EnvironmentConnectApprovalPendingError","code":"connect_approval_pending","traceId":"$TRACE"}""")
        credentials.remove(subject)
        val scope = r.form["scope"] ?: "orchestration:read orchestration:operate access:read access:write relay:read"
        return issue(Session(proof.thumbprint, scope, bound == "", r.form["account_session"]).also { it.revoked = revoked; sessions.add(it) })
    }

    private fun issue(session: Session): Answer {
        val token = "machine-token-synthetic-${UUID.randomUUID()}"
        tokens[token] = Token(session, now() + lifetime)
        issued.add(token)
        return Answer(200, """{"access_token":"$token","issued_token_type":"$ACCESS","token_type":"$tokenType","expires_in":$lifetime,"scope":"${session.scope}"}""")
    }

    private fun authorized(r: Seen, then: (String) -> Answer): Answer {
        val token = r.header("authorization")?.takeIf { it.startsWith("DPoP ") }?.removePrefix("DPoP ") ?: return invalid("missing_credential")
        val known = tokens[token]
        if (known == null || known.session.revoked || now() >= known.expires) return invalid("invalid_credential")
        val proof = proofs.check(r.header("dpop"), r.method, origin + r.path, token, known.session.key)
        return if (proof.failure != null) invalid("invalid_credential", proof.failure) else then(token)
    }

    private fun ticket(token: String): String = "ticket-synthetic-${UUID.randomUUID()}".also { tickets[it] = tokens.getValue(token).session.key; issued.add(it) }

    private fun upgrade(r: Seen): Answer {
        val ticket = r.query["wsTicket"].orEmpty()
        val key = tickets[ticket] ?: return invalid("invalid_credential")
        val proof = proofs.check(r.query["dpop"], "GET", "$origin/ws", ticket, key)
        return if (proof.failure != null) invalid("invalid_credential", proof.failure) else Answer(101, "", socket = { unasked + rpc(it) })
    }

    private fun rpc(text: String): List<String> {
        val id = Regex("\"id\":\"([^\"]+)\"").find(text)?.groupValues?.get(1)
        return when {
            "\"Ping\"" in text -> listOf("""{"_tag":"Pong"}""")
            "subscribeShell" in text -> listOf("""{"_tag":"Chunk","requestId":"$id","values":[{"kind":"snapshot","snapshot":{"projects":[],"threads":[${List(threads) { """{"id":"t$it","title":"Private title $it"}""" }.joinToString(",")}]}}]}""")
            "server.getConfig" in text -> listOf("""{"_tag":"Exit","requestId":"$id","exit":{"_tag":"Success","value":{"directEndpoints":[$directEndpoints]}}}""")
            else -> emptyList()
        }
    }

    private fun invalid(reason: String, dpop: String? = null) =
        Answer(401, """{"_tag":"EnvironmentAuthInvalidError","code":"auth_invalid","reason":"$reason"${dpop?.let { ",\"dpopFailureReason\":\"$it\"" }.orEmpty()},"traceId":"$TRACE"}""")
}
