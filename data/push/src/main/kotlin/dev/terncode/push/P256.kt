package dev.terncode.push

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.KeyAgreement

/** A push that is not shown. Carries a reason and nothing from the message. */
class PushRejected(val reason: Reason) : Exception(reason.name) {
    enum class Reason { SIZE, HEADER, POINT, TAG, PADDING, VERSION, ENVELOPE, KEY }
}

/**
 * P-256 points and keys on platform crypto. Keys travel as SubjectPublicKeyInfo with the named curve, because that is
 * what every provider (JDK, Conscrypt, Android Keystore) reads the same way.
 */
object P256 {
    const val POINT_BYTES = 65

    private val SPKI = BigInteger("3059301306072a8648ce3d020106082a8648ce3d030107034200", 16).toByteArray()
    private val P = BigInteger("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff", 16)
    private val B = BigInteger("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b", 16)

    /** Only an uncompressed point on the curve; checked here and not left to the provider. */
    fun publicKey(point: ByteArray): PublicKey {
        if (point.size != POINT_BYTES || point[0] != 4.toByte() || !onCurve(point)) throw PushRejected(PushRejected.Reason.POINT)
        return KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(SPKI + point))
    }

    fun point(key: PublicKey): ByteArray {
        val spki = key.encoded
        require(spki.size == SPKI.size + POINT_BYTES && spki.copyOf(SPKI.size).contentEquals(SPKI)) { "not a P-256 key" }
        return spki.copyOfRange(SPKI.size, spki.size)
    }

    fun generate(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    private fun onCurve(point: ByteArray): Boolean {
        val x = BigInteger(1, point.copyOfRange(1, 33))
        val y = BigInteger(1, point.copyOfRange(33, 65))
        if (x >= P || y >= P) return false
        val right = x.pow(3) - x.multiply(BigInteger.valueOf(3)) + B
        return y.multiply(y).mod(P) == right.mod(P)
    }
}

/** The private half. On the phone this is an Android Keystore key, whose bytes never leave the Keystore. */
interface ReceiverKey {
    val point: ByteArray

    /** The raw 32-byte ECDH secret. [peer] has already been checked to be on the curve. */
    fun agree(peer: PublicKey): ByteArray
}

class SoftwareKey(private val pair: KeyPair) : ReceiverKey {
    override val point: ByteArray = P256.point(pair.public)

    override fun agree(peer: PublicKey): ByteArray = KeyAgreement.getInstance("ECDH").run {
        init(pair.private)
        doPhase(peer, true)
        generateSecret()
    }

    companion object {
        fun generate() = SoftwareKey(P256.generate())
    }
}
