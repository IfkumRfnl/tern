package dev.terncode.connect

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Names taken from a server's answer. Anything that does not look like an identifier is not repeated. */
object SafeName {
    private val CODE = Regex("[a-z][a-z0-9_]{0,63}")
    private val SCOPE = Regex("[a-z][a-z-]{0,31}:[a-z][a-z-]{0,31}")
    private val CLAIM = Regex("[A-Za-z_][A-Za-z0-9_]{0,31}")
    private val TRACE = Regex("[0-9a-f]{16,32}")

    const val UNRECOGNISED = "unrecognised"

    fun code(text: String?): String? = text?.let { if (CODE.matches(it)) it else UNRECOGNISED }
    fun scope(text: String): String = if (SCOPE.matches(text)) text else UNRECOGNISED
    fun claim(text: String): String = if (CLAIM.matches(text)) text else UNRECOGNISED
    fun trace(text: String?): String? = text?.takeIf(TRACE::matches)
}

/**
 * A step that did not work: its name, the HTTP status and the server's error code. Never the body, the URL, or a
 * cause, because those can carry tokens, codes or addresses.
 */
class ConnectFailure(
    val step: String,
    val status: Int?,
    val code: String,
    val reason: String? = null,
    val trace: String? = null,
    val retryAfterSeconds: Int? = null,
) : RuntimeException(listOfNotNull(step, status?.let { "HTTP $it" }, code, reason).joinToString(", "), null, false, true) {

    /**
     * The service does not let this app through. Nothing is repeated or worked around (plan 4.4.9). An answer that is
     * not the service's own (a network sign-in page, another program on the port) is a failure, not a block.
     */
    val isBlock: Boolean get() = code in BLOCKS || "captcha" in code || code.startsWith("unsupported_")

    val isApprovalPending: Boolean get() = code == APPROVAL_PENDING
    val isClockProblem: Boolean get() = reason == "time_window"

    /** The request did not leave this PC. */
    val notSent: Boolean get() = status == null && code in NOT_SENT

    /** The service itself said no, by name: it issued nothing. Every other failure leaves that open. */
    val refused: Boolean get() = status != null && status in 400..499 && code !in UNNAMED

    /**
     * T3 Connect decided nothing: it did not answer or failed itself. Not so when it names the machine as what failed. (T3
     * `isRelayOutage`, managedRelay.ts at d162d2b47b.)
     */
    val isRelayOutage: Boolean get() = step in RELAY && (if (status == null) code.startsWith("network_") || code == WAIT_FIRST else status >= 500 && code !in OF_THE_MACHINE)

    /** T3 Connect says that this sign-in or this machine's link does not count any more (T3 `isRelayRefusal`). */
    val isRelayRefusal: Boolean get() = step in RELAY && (code == "auth_invalid" || reason == "environment_link_not_found" || (status == 401 || status == 403) && code in setOf(NO_CODE, SafeName.UNRECOGNISED))

    companion object {
        private val RELAY = setOf("exchange", "connect")
        private val OF_THE_MACHINE = setOf("environment_endpoint_unavailable", "environment_endpoint_timed_out", "environment_link_failed")
        const val APPROVAL_PENDING = "connect_approval_pending"
        const val NOT_THE_SERVICE = "not_the_service"
        const val INCOMPLETE = "incomplete_answer"
        const val WAIT_FIRST = "wait_first"
        private const val NO_CODE = "no_error_code"
        private val BLOCKS = setOf("native_api_disabled", "no_usable_method", "host_not_allowed", "unexpected_answer", "edge_refused")
        private val NOT_SENT = setOf("network_refused", "network_name_not_found", "host_not_allowed", WAIT_FIRST)
        private val UNNAMED = setOf(NO_CODE, SafeName.UNRECOGNISED, NOT_THE_SERVICE, "unexpected_answer", "edge_refused", "redirect_refused")

        /**
         * T3's relay and machines: `{_tag, code, reason, dpopFailureReason, traceId}`. Clerk: `{errors: [{code}]}`.
         * [edge]: the answer carries the mark of the network the service itself runs on.
         */
        fun of(step: String, status: Int, body: String, retryAfter: String? = null, edge: Boolean = false): ConnectFailure {
            val json = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject
            val clerk = json?.list("errors")?.firstOrNull()
            val named = SafeName.code(clerk?.string("code") ?: json?.string("code"))
            val code = named ?: if (edge && status == 403) "edge_refused" else NO_CODE
            val reason = SafeName.code(json?.string("dpopFailureReason") ?: json?.string("reason"))
            val lockout = clerk?.obj("meta")?.number("lockout_expires_in_seconds")?.takeIf { it in 1..MAX_WAIT }?.toInt()
            return ConnectFailure(step, status, code, reason, SafeName.trace(json?.string("traceId") ?: json?.string("clerk_trace_id")),
                lockout ?: RetryHolds.seconds(retryAfter, System.currentTimeMillis()))
        }

        fun network(step: String, cause: Exception): ConnectFailure = ConnectFailure(step, null, when (cause) {
            is UnknownHostException -> "network_name_not_found"
            is SocketTimeoutException -> "network_timeout"
            is ConnectException -> "network_refused"
            is SSLException -> "network_tls"
            else -> "network_error"
        })

        internal const val MAX_WAIT = 86_400L
    }
}

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
internal fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
internal fun JsonObject.list(key: String): List<JsonObject> = (this[key] as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
internal fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
internal fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong()
internal fun JsonObject.strings(key: String): List<String> =
    (this[key] as? JsonArray)?.filterIsInstance<JsonPrimitive>()?.mapNotNull { it.contentOrNull }.orEmpty()
