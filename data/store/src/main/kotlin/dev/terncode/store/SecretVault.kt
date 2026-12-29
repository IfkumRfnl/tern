package dev.terncode.store

import java.security.GeneralSecurityException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Sealed(val iv: ByteArray, val ciphertext: ByteArray)

/** The key that secrets were sealed with is gone for good. For whoever provides it, if it finds out. */
class KeyInvalidated : GeneralSecurityException("the key is gone")

/** The secret is there, and could not be opened or sealed this time. Says of which kind, and nothing else. */
class VaultUnavailable(cause: Exception) : RuntimeException(cause.javaClass.name, null, false, false)

/**
 * Tokens in the user file, encrypted with AES-GCM. [key] is the key of the Android Keystore in the app and never part of
 * the file. The name of a secret is authenticated with it, so a token cannot be moved under another machine's name.
 *
 * Only a tag that fails or a key that is gone means that there is no secret any more: then the user pairs again. The
 * Keystore fails for many other reasons, and those pass (docs/decisions/011.11).
 */
class SecretVault(private val store: UserStore, private val key: () -> SecretKey) {
    /** Throws [VaultUnavailable], and then what was there is there still. */
    fun put(name: String, secret: String) = store.putSecret(name, trying { seal(name, secret) })

    private fun seal(name: String, secret: String): Sealed {
        val cipher = Cipher.getInstance(AES_GCM)
        // The Keystore insists on making the IV itself; other providers make a random one too.
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val sealed = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        return Sealed(cipher.iv, sealed)
    }

    /** Null when there is none, or when it was sealed with another key or changed. Throws [VaultUnavailable]. */
    fun get(name: String): String? {
        val sealed = store.secret(name) ?: return null
        return trying { open(name, sealed) }
    }

    private fun open(name: String, sealed: Sealed): String? = try {
        val cipher = Cipher.getInstance(AES_GCM)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, sealed.iv))
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        String(cipher.doFinal(sealed.ciphertext), Charsets.UTF_8)
    } catch (e: Exception) {
        if (isOver(e)) null else throw e
    }

    /** Android's own exception is not known here by its class. */
    private fun isOver(e: Exception) = e is AEADBadTagException || generateSequence(e as Throwable) { it.cause }.take(DEEPEST).any { it is KeyInvalidated || it.javaClass.name == ANDROID_INVALIDATED }

    /** Once more at once, with a new cipher: the Keystore's service may just have been started again. */
    private fun <T> trying(step: () -> T): T = try {
        step()
    } catch (_: Exception) {
        try {
            step()
        } catch (e: Exception) {
            throw VaultUnavailable(e)
        }
    }

    fun delete(name: String) = store.deleteSecret(name)

    private companion object {
        const val AES_GCM = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val DEEPEST = 8
        const val ANDROID_INVALIDATED = "android.security.keystore.KeyPermanentlyInvalidatedException"
    }
}
