package dev.terncode.push

import dev.terncode.push.PushRejected.Reason
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.SecureRandom

/** The public half of a phone: where nothing is secret except [auth], which only phone and bridge know. */
class PushTarget(val point: ByteArray, val auth: ByteArray) {
    init {
        if (auth.size != AUTH_BYTES) throw PushRejected(Reason.SIZE)
        P256.publicKey(point)
    }

    override fun toString() = "PushTarget"

    companion object {
        const val AUTH_BYTES = 16
    }
}

/**
 * RFC 8291 message encryption. Every body has one of [BODY_SIZES]. Stricter than the RFC when reading: the record size
 * must be the 4096 we always write (it is the only header field the tag does not cover), so any changed bit is refused.
 */
object WebPush {
    val BODY_SIZES = listOf(512, 1024, 2048, 4096)
    private const val RECORD_SIZE = 4096
    private const val HEADER_BYTES = Aes128Gcm.SALT_BYTES + 4 + 1 + P256.POINT_BYTES
    private const val OVERHEAD = HEADER_BYTES + 1 + Aes128Gcm.TAG_BYTES
    const val MAX_PLAINTEXT = 4096 - OVERHEAD
    private val INFO = "WebPush: info\u0000".encodeToByteArray()

    fun encrypt(plain: ByteArray, target: PushTarget): ByteArray {
        val size = BODY_SIZES.firstOrNull { it - OVERHEAD >= plain.size } ?: throw PushRejected(Reason.SIZE)
        val salt = ByteArray(Aes128Gcm.SALT_BYTES).also(SecureRandom()::nextBytes)
        return seal(plain, target, SoftwareKey.generate(), salt, size)
    }

    internal fun seal(plain: ByteArray, target: PushTarget, sender: ReceiverKey, salt: ByteArray, bodyBytes: Int): ByteArray {
        val shared = sender.agree(P256.publicKey(target.point))
        val ikm = inputKey(shared, target.auth, target.point, sender.point)
        val record = Aes128Gcm.seal(ikm, salt, plain, bodyBytes - HEADER_BYTES)
        return ByteBuffer.allocate(bodyBytes).put(salt).putInt(RECORD_SIZE).put(P256.POINT_BYTES.toByte())
            .put(sender.point).put(record).array()
    }

    /** Throws [PushRejected] and nothing else, whatever the bytes are. */
    fun decrypt(body: ByteArray, key: ReceiverKey, auth: ByteArray): ByteArray {
        if (body.size < OVERHEAD || body.size > BODY_SIZES.last()) throw PushRejected(Reason.SIZE)
        val buffer = ByteBuffer.wrap(body)
        val salt = ByteArray(Aes128Gcm.SALT_BYTES).also { buffer.get(it) }
        if (buffer.getInt() != RECORD_SIZE || buffer.get().toInt() != P256.POINT_BYTES) throw PushRejected(Reason.HEADER)
        val senderPoint = ByteArray(P256.POINT_BYTES).also { buffer.get(it) }
        val record = ByteArray(buffer.remaining()).also { buffer.get(it) }
        val peer = P256.publicKey(senderPoint)
        val shared = try {
            key.agree(peer)
        } catch (_: GeneralSecurityException) {
            throw PushRejected(Reason.KEY)
        } catch (_: ProviderException) { // the Android Keystore's unchecked failures
            throw PushRejected(Reason.KEY)
        }
        return Aes128Gcm.open(inputKey(shared, auth, key.point, senderPoint), salt, record)
    }

    internal fun inputKey(shared: ByteArray, auth: ByteArray, receiver: ByteArray, sender: ByteArray) =
        Hkdf.expand(Hkdf.extract(auth, shared), INFO + receiver + sender, 32)
}
