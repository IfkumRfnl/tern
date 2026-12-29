package dev.terncode.push

import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/**
 * Everything a sender needs to push to one phone. Secret: whoever has it can send pushes the phone believes.
 * As text it is one line with a checksum, for copying by hand or by cable.
 */
class PushAddress(val endpoint: String, val target: PushTarget) {
    val host: String get() = URI(endpoint).host

    /** Safe to show and to log. */
    val fingerprint: String
        get() = digest(endpoint.encodeToByteArray() + target.point + target.auth).copyOf(6).joinToString("") { "%02x".format(it) }

    fun toLine(): String {
        val json = Json.encodeToString(Wire.serializer(), Wire(endpoint, encode(target.point), encode(target.auth)))
        val head = PREFIX + encode(json.encodeToByteArray())
        return "$head.${checksum(head)}"
    }

    override fun toString() = "PushAddress($fingerprint)"

    @Serializable
    private class Wire(val endpoint: String, val p256dh: String, val auth: String)

    companion object {
        private const val PREFIX = "TCPUSH1."
        private const val MAX_ENDPOINT = 1024

        /** https with a host, and nothing in it that could send a request elsewhere than it shows. */
        fun acceptable(endpoint: String): Boolean = try {
            val uri = URI(endpoint)
            endpoint.length <= MAX_ENDPOINT && uri.scheme == "https" && !uri.host.isNullOrEmpty() &&
                uri.rawUserInfo == null && uri.rawFragment == null
        } catch (_: URISyntaxException) {
            false
        }

        fun parse(line: String): PushAddress? {
            val head = line.trim().substringBeforeLast('.', "")
            if (!head.startsWith(PREFIX) || line.trim() != "$head.${checksum(head)}") return null
            return try {
                val wire = Json.decodeFromString(Wire.serializer(), decode(head.removePrefix(PREFIX)).decodeToString())
                if (acceptable(wire.endpoint)) PushAddress(wire.endpoint, PushTarget(decode(wire.p256dh), decode(wire.auth))) else null
            } catch (_: SerializationException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: PushRejected) {
                null
            }
        }

        private fun checksum(head: String) = encode(digest(head.encodeToByteArray()).copyOf(6))
        private fun digest(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        private fun encode(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        private fun decode(s: String) = Base64.getUrlDecoder().decode(s)
    }
}
