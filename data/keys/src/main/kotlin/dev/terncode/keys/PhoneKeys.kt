package dev.terncode.keys

import android.content.Context
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import dev.terncode.connect.EcdsaDer
import dev.terncode.connect.P256PublicKey
import dev.terncode.connect.ProofKey
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.ProviderException
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** The Keystore did not do it this time. Names the kind of failure and nothing else. */
class KeyFailure(kind: String) : RuntimeException(kind, null, false, false)

/**
 * The phone's two keys: the P-256 key every token is bound to, and the AES key that seals the tokens on the disk. Both are
 * made inside the Keystore, in its separate chip where there is one, and cannot be taken out. Every call may wait for that
 * chip: never on the main thread.
 */
class PhoneKeys(context: Context) {
    private val folder = context.noBackupFilesDir
    private val proofs = KeptKey(KeystoreShelf(PROOF, ::makeProof) { it as? KeyStore.PrivateKeyEntry }, FileMark(File(folder, "proof-key-made")))
    private val storages = KeptKey(KeystoreShelf(STORAGE, ::makeStorage) { (it as? KeyStore.SecretKeyEntry)?.secretKey }, FileMark(File(folder, "storage-key-made")))

    val proof: ProofKey = Proof()

    /** For SecretVault. */
    fun storage(): SecretKey = used { storages.get() }

    /** Both keys anew. Whatever was bound to the old ones or sealed with them is lost: every machine is paired again. */
    fun reset() = used {
        proofs.reset()
        storages.reset()
    }

    /** Off the main thread, and with unchecked failures only: whoever asks (:data:net) treats those as "not this time". */
    private inline fun <T> used(work: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper()) { "keys are used off the main thread" }
        try {
            return work()
        } catch (e: GeneralSecurityException) {
            throw KeyFailure(e.javaClass.simpleName)
        } catch (e: IOException) {
            throw KeyFailure(e.javaClass.simpleName)
        }
    }

    private inner class Proof : ProofKey {
        @Volatile
        private var of: Pair<KeyStore.PrivateKeyEntry, P256PublicKey>? = null

        /** Of the key that signs now: a reset makes another one. */
        override val publicKey: P256PublicKey
            get() {
                val entry = used { proofs.get() }
                of?.takeIf { it.first === entry }?.let { return it.second }
                val point = used { (entry.certificate.publicKey as ECPublicKey).w }
                return P256PublicKey(fixed(point.affineX), fixed(point.affineY)).also { of = entry to it }
            }

        override fun sign(input: ByteArray): ByteArray = used {
            val der = Signature.getInstance("SHA256withECDSA").run {
                initSign(proofs.get().privateKey)
                update(input)
                sign()
            }
            EcdsaDer.toRaw(der)
        }
    }

    private class KeystoreShelf<K : Any>(private val alias: String, private val create: () -> Unit, private val read: (KeyStore.Entry) -> K?) : KeyShelf<K> {
        override fun find(): K? {
            val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (!store.containsAlias(alias)) return null
            // There, but not readable, is a failure and not a missing key.
            return store.getEntry(alias, null)?.let(read) ?: throw KeyMissing()
        }

        override fun make(): K {
            create()
            return checkNotNull(find()) { "the Keystore did not keep the key" }
        }

        override fun delete() {
            val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
            if (store.containsAlias(alias)) store.deleteEntry(alias)
        }
    }

    private class FileMark(private val file: File) : MadeMark {
        private val missing = File(file.path + "-missed")
        override val isThere get() = file.exists()

        override var missed: Missed?
            get() = runCatching { missing.readText().split(' ').let { Missed(it[0].toInt(), it[1].toLong()) } }.getOrNull()
            set(value) {
                if (value == null) missing.delete() else missing.writeText("${value.starts} ${value.since}")
            }

        override fun remove() {
            file.delete()
        }

        override fun put() {
            file.createNewFile()
        }
    }

    private fun makeProof() = inChip { chip ->
        val spec = KeyGenParameterSpec.Builder(PROOF, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setIsStrongBoxBacked(chip)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply { initialize(spec) }.generateKeyPair()
    }

    private fun makeStorage() = inChip { chip ->
        val spec = KeyGenParameterSpec.Builder(STORAGE, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_BITS)
            .setIsStrongBoxBacked(chip)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    /** In the separate chip, else in the processor's own secure part. */
    private fun inChip(make: (Boolean) -> Any?) {
        try {
            make(true)
        } catch (_: StrongBoxUnavailableException) {
            make(false)
        } catch (_: ProviderException) {
            // It has one that does not do this kind of key.
            make(false)
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val PROOF = "tern.proof.1"
        const val STORAGE = "tern.storage.1"
        const val AES_BITS = 256

        fun fixed(value: BigInteger): ByteArray {
            val bytes = value.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else it }
            return ByteArray(32 - bytes.size) + bytes
        }
    }
}
