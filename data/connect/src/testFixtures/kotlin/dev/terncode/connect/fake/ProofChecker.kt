package dev.terncode.connect.fake

import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/**
 * The verifier's side of a proof, written from RFC 9449 section 4.3 without using the code under test. The relay's and
 * the machine's failure names are T3's. [ProofCheckerTest] checks it against the RFC's own proofs.
 */
class ProofChecker(private val now: () -> Long) {
    private val used = ConcurrentHashMap.newKeySet<String>()

    class Result(val failure: String?, val thumbprint: String)

    fun check(proof: String?, method: String, url: String, token: String? = null, thumbprint: String? = null, consume: Boolean = true): Result {
        val parts = proof?.split('.')?.takeIf { it.size == 3 } ?: return Result("invalid_proof", "")
        val header = json(parts[0])
        val claims = json(parts[1])
        val jwk = header.getValue("jwk").jsonObject
        val key = jkt(jwk)
        fun fail(name: String) = Result(name, key)
        if (header.keys != setOf("typ", "alg", "jwk") || text(header, "typ") != "dpop+jwt" || text(header, "alg") != "ES256" || "d" in jwk) return fail("invalid_proof")
        if (thumbprint != null && thumbprint != key) return fail("key_mismatch")
        if (text(claims, "htm") != method || text(claims, "htu") != url) return fail("request_mismatch")
        if (token != null && claims["ath"]?.jsonPrimitive?.content != encode(sha256(token))) return fail("token_mismatch")
        if (!signed(jwk, "${parts[0]}.${parts[1]}", parts[2])) return fail("invalid_proof")
        if (abs(now() - claims.getValue("iat").jsonPrimitive.long) > 300) return fail("time_window")
        if (consume && !used.add("$key:${text(claims, "jti")}")) return fail("replay")
        return Result(null, key)
    }

    private fun signed(jwk: JsonObject, input: String, signature: String): Boolean {
        val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
        val point = ECPoint(BigInteger(1, decode(text(jwk, "x"))), BigInteger(1, decode(text(jwk, "y"))))
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, curve))
        return Signature.getInstance("SHA256withECDSAinP1363Format").run { initVerify(key); update(input.toByteArray()); verify(decode(signature)) }
    }

    private fun jkt(jwk: JsonObject) = encode(sha256("""{"crv":"${text(jwk, "crv")}","kty":"${text(jwk, "kty")}","x":"${text(jwk, "x")}","y":"${text(jwk, "y")}"}"""))
    private fun json(part: String) = Json.parseToJsonElement(String(decode(part))).jsonObject
    private fun text(json: JsonObject, name: String) = json.getValue(name).jsonPrimitive.content
    private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    private fun encode(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun decode(text: String) = Base64.getUrlDecoder().decode(text)
}
