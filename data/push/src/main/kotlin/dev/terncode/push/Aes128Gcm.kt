package dev.terncode.push

import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** RFC 5869 with SHA-256, one block of output. */
internal object Hkdf {
    fun extract(salt: ByteArray, ikm: ByteArray): ByteArray = hmac(salt, ikm)

    fun expand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        require(length <= 32)
        return hmac(prk, info + 1).copyOf(length)
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }
}

/** RFC 8188 "aes128gcm", exactly one record. Web push never has more (RFC 8291 section 4). */
internal object Aes128Gcm {
    const val SALT_BYTES = 16
    const val TAG_BYTES = 16
    private const val LAST_RECORD: Byte = 2
    private val KEY_INFO = "Content-Encoding: aes128gcm\u0000".encodeToByteArray()
    private val NONCE_INFO = "Content-Encoding: nonce\u0000".encodeToByteArray()

    class Keys(val key: ByteArray, val nonce: ByteArray)

    fun keys(ikm: ByteArray, salt: ByteArray): Keys {
        val prk = Hkdf.extract(salt, ikm)
        return Keys(Hkdf.expand(prk, KEY_INFO, 16), Hkdf.expand(prk, NONCE_INFO, 12))
    }

    /** [recordBytes] is the size of the result: plaintext, delimiter, zero padding, tag. */
    fun seal(ikm: ByteArray, salt: ByteArray, plain: ByteArray, recordBytes: Int): ByteArray {
        val padded = plain.copyOf(recordBytes - TAG_BYTES)
        padded[plain.size] = LAST_RECORD
        return cipher(Cipher.ENCRYPT_MODE, keys(ikm, salt)).doFinal(padded)
    }

    fun open(ikm: ByteArray, salt: ByteArray, record: ByteArray): ByteArray {
        if (record.size <= TAG_BYTES) throw PushRejected(PushRejected.Reason.SIZE)
        val padded = try {
            cipher(Cipher.DECRYPT_MODE, keys(ikm, salt)).doFinal(record)
        } catch (_: GeneralSecurityException) {
            throw PushRejected(PushRejected.Reason.TAG)
        }
        var end = padded.size - 1
        while (end >= 0 && padded[end] == 0.toByte()) end--
        if (end < 0 || padded[end] != LAST_RECORD) throw PushRejected(PushRejected.Reason.PADDING)
        return padded.copyOf(end)
    }

    private fun cipher(mode: Int, keys: Keys) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(TAG_BYTES * 8, keys.nonce))
    }
}
