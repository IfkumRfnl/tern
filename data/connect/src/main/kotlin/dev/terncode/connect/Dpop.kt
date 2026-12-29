// Proof shape from pingdotgg/t3code packages/shared/src/dpop.ts, approval code from packages/contracts/src/auth.ts
// (connectDeviceVerificationCode), both @58a4e59 (MIT, NOTICE); RFC 9449 and RFC 7638.
package dev.terncode.connect

import java.security.MessageDigest
import java.util.Base64
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl

fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
fun base64UrlDecode(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
internal fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))

/** RFC 7638: the required members only, sorted by name, no white space. */
object JwkThumbprint {
    fun of(requiredMembers: Map<String, String>): String =
        base64Url(sha256(JsonObject(requiredMembers.toSortedMap().mapValues { JsonPrimitive(it.value) }).toString()))
}

class P256PublicKey(x: ByteArray, y: ByteArray) {
    val members: Map<String, String>

    init {
        require(x.size == 32 && y.size == 32) { "P-256 coordinates are 32 bytes" }
        members = mapOf("kty" to "EC", "crv" to "P-256", "x" to base64Url(x), "y" to base64Url(y))
    }

    val thumbprint: String = JwkThumbprint.of(members)

    /** The code the host shows for this key when it asks for approval. */
    val approvalCode: String get() = approvalCode(thumbprint)

    companion object {
        private const val PAIRING_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        private const val BASE64URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

        fun approvalCode(thumbprint: String): String =
            thumbprint.take(8).map { PAIRING_ALPHABET[BASE64URL.indexOf(it).coerceAtLeast(0) % PAIRING_ALPHABET.length] }
                .joinToString("").let { "${it.take(4)}-${it.drop(4)}" }
    }
}

/** The private half: in memory for the spike, in the Android Keystore for the app. */
interface ProofKey {
    val publicKey: P256PublicKey

    /** ES256 over [input]: r and s, 32 bytes each. */
    fun sign(input: ByteArray): ByteArray
}

class DpopProofs(private val key: ProofKey, private val clock: ServerClock) {
    val thumbprint: String get() = key.publicKey.thumbprint
    val approvalCode: String get() = key.publicKey.approvalCode

    /** One proof for one request. [token] is the access token, or the socket ticket, presented with it. */
    fun create(method: String, url: HttpUrl, token: Secret? = null): Secret {
        val header = buildJsonObject {
            put("typ", "dpop+jwt"); put("alg", "ES256")
            put("jwk", JsonObject(key.publicKey.members.mapValues { JsonPrimitive(it.value) }))
        }
        val payload = buildJsonObject {
            put("htm", method)
            put("htu", url.newBuilder().query(null).fragment(null).build().toString())
            put("iat", clock.epochSeconds(url))
            put("jti", UUID.randomUUID().toString())
            if (token != null) put("ath", base64Url(sha256(token.reveal())))
        }
        val input = "${part(header)}.${part(payload)}"
        val signature = key.sign(input.toByteArray(Charsets.US_ASCII))
        require(signature.size == 64) { "ES256 signature size" }
        return Secret("$input.${base64Url(signature)}")
    }

    private fun part(json: JsonObject) = base64Url(json.toString().toByteArray(Charsets.UTF_8))
}
