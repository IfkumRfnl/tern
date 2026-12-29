package dev.terncode.spike.s5

import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.terncode.push.P256
import dev.terncode.push.PushTarget
import dev.terncode.push.ReceiverKey
import dev.terncode.push.SoftwareKey
import dev.terncode.push.WebPush
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.KeyAgreement

/** The phone's private key: in the Android Keystore, or, if that cannot do it here, in private preferences. */
internal class PhoneKey(val key: ReceiverKey, val inKeystore: Boolean) {
    companion object {
        private const val ALIAS = "s5-push"
        private const val STORE = "AndroidKeyStore"
        private const val SOFT_PRIVATE = "softPrivate"
        private const val SOFT_POINT = "softPoint"

        fun load(prefs: SharedPreferences): PhoneKey? {
            val soft = prefs.getString(SOFT_PRIVATE, null)
            if (soft != null) {
                val private = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(decode(soft)))
                return PhoneKey(SoftwareKey(KeyPair(P256.publicKey(decode(prefs.getString(SOFT_POINT, "")!!)), private)), false)
            }
            return keystore()?.let { PhoneKey(it, true) }
        }

        /** Slow (key generation). The Keystore key is used only if a message really can be decrypted with it. */
        fun create(prefs: SharedPreferences, problem: (String) -> Unit): PhoneKey {
            delete(prefs)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                try {
                    generate()
                    val key = checkNotNull(keystore())
                    selfTest(key)
                    return PhoneKey(key, true)
                } catch (e: Exception) { // vendor Keystores fail in many ways; the name says which
                    problem("keystore:" + e.javaClass.simpleName)
                    delete(prefs)
                }
            }
            val pair = P256.generate()
            val key = SoftwareKey(pair)
            selfTest(key)
            prefs.edit().putString(SOFT_PRIVATE, encode(pair.private.encoded)).putString(SOFT_POINT, encode(key.point)).commit()
            return PhoneKey(key, false)
        }

        fun delete(prefs: SharedPreferences) {
            KeyStore.getInstance(STORE).apply { load(null) }.deleteEntry(ALIAS)
            prefs.edit().remove(SOFT_PRIVATE).remove(SOFT_POINT).commit()
        }

        private fun selfTest(key: ReceiverKey) {
            val auth = ByteArray(PushTarget.AUTH_BYTES) { it.toByte() }
            val text = "self test".encodeToByteArray()
            check(WebPush.decrypt(WebPush.encrypt(text, PushTarget(key.point, auth)), key, auth).contentEquals(text))
        }

        private fun generate() {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
                initialize(
                    KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_AGREE_KEY)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1")).build(),
                )
                generateKeyPair()
            }
        }

        private fun keystore(): ReceiverKey? {
            val store = KeyStore.getInstance(STORE).apply { load(null) }
            val certificate = store.getCertificate(ALIAS) ?: return null
            val private = store.getKey(ALIAS, null) as PrivateKey
            return object : ReceiverKey {
                override val point = P256.point(certificate.publicKey)

                override fun agree(peer: PublicKey): ByteArray = KeyAgreement.getInstance("ECDH", STORE).run {
                    init(private)
                    doPhase(peer, true)
                    generateSecret()
                }
            }
        }

        fun encode(b: ByteArray): String = Base64.encodeToString(b, Base64.NO_WRAP)
        fun decode(s: String): ByteArray = Base64.decode(s, Base64.NO_WRAP)
    }
}
