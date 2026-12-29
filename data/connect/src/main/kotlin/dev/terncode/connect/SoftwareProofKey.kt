package dev.terncode.connect

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/** A P-256 key in memory, for the spike only. The app's key lives in the Android Keystore and is never exported. */
class SoftwareProofKey private constructor(private val private: PrivateKey, private val public: ECPublicKey) : ProofKey {
    override val publicKey = P256PublicKey(fixed(public.w.affineX), fixed(public.w.affineY))

    override fun sign(input: ByteArray): ByteArray =
        EcdsaDer.toRaw(Signature.getInstance("SHA256withECDSA").run { initSign(private); update(input); sign() })

    fun export() = Secret("${base64Url(private.encoded)}.${base64Url(public.encoded)}")

    companion object {
        fun generate(): SoftwareProofKey {
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            return SoftwareProofKey(pair.private, pair.public as ECPublicKey)
        }

        fun import(saved: Secret): SoftwareProofKey {
            val (private, public) = saved.reveal().split(".").map(::base64UrlDecode)
            val keys = KeyFactory.getInstance("EC")
            return SoftwareProofKey(keys.generatePrivate(PKCS8EncodedKeySpec(private)), keys.generatePublic(X509EncodedKeySpec(public)) as ECPublicKey)
        }
    }
}

/** Java and the Android Keystore sign in DER; a JWT wants r and s at a fixed 32 bytes each. */
object EcdsaDer {
    fun toRaw(der: ByteArray): ByteArray {
        require(der.size in 8..72 && der[0] == 0x30.toByte() && der[1].toInt() == der.size - 2) { "DER sequence" }
        val (r, next) = integer(der, 2)
        val (s, end) = integer(der, next)
        require(end == der.size) { "DER trailing bytes" }
        return fixed(r) + fixed(s)
    }

    private fun integer(der: ByteArray, at: Int): Pair<BigInteger, Int> {
        require(at + 2 <= der.size && der[at] == 0x02.toByte()) { "DER integer" }
        val length = der[at + 1].toInt()
        require(length in 1..33 && at + 2 + length <= der.size) { "DER length" }
        return BigInteger(der.copyOfRange(at + 2, at + 2 + length)) to at + 2 + length
    }
}

private fun fixed(value: BigInteger): ByteArray {
    require(value.signum() >= 0 && value.bitLength() <= 256) { "not a 256 bit number" }
    val bytes = value.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }
    return ByteArray(32 - bytes.size) + bytes
}
