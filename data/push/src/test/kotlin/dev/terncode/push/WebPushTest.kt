package dev.terncode.push

import dev.terncode.push.PushRejected.Reason
import java.util.Random
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class WebPushTest {
    private val rfc = Rfc8291

    @Test fun `RFC 8291 intermediate values`() {
        assertArrayEquals(rfc.ecdhSecret, rfc.receiver.agree(P256.publicKey(rfc.asPublic)))
        assertArrayEquals(rfc.ecdhSecret, rfc.sender.agree(P256.publicKey(rfc.uaPublic)))
        val ikm = WebPush.inputKey(rfc.ecdhSecret, rfc.auth, rfc.uaPublic, rfc.asPublic)
        assertArrayEquals(rfc.ikm, ikm)
        assertArrayEquals(rfc.prk, Hkdf.extract(rfc.salt, ikm))
        val keys = Aes128Gcm.keys(ikm, rfc.salt)
        assertArrayEquals(rfc.cek, keys.key)
        assertArrayEquals(rfc.nonce, keys.nonce)
    }

    @Test fun `RFC 8291 message encrypts byte for byte`() =
        assertArrayEquals(rfc.body, WebPush.seal(rfc.plaintext, rfc.target, rfc.sender, rfc.salt, rfc.body.size))

    @Test fun `RFC 8291 message decrypts`() =
        assertArrayEquals(rfc.plaintext, WebPush.decrypt(rfc.body, rfc.receiver, rfc.auth))

    @Test fun `RFC 5869 case 1`() {
        val prk = Hkdf.extract(ByteArray(13) { it.toByte() }, ByteArray(22) { 0x0b })
        assertEquals("077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5", prk.hex())
        val okm = Hkdf.expand(prk, ByteArray(10) { (0xf0 + it).toByte() }, 32)
        assertEquals("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf", okm.hex())
    }

    /** RFC 8188 3.1 (no key id, one record) and 3.2 (two records), at the layer below web push. */
    @Test fun `RFC 8188 vectors`() {
        val one = b64("I1BsxtFttlv3u_Oo94xnmwAAEAAA-NAVub2qFgBEuQKRapoZu-IxkIva3MEB1PD-ly8Thjg")
        val plain = Aes128Gcm.open(b64("yqdlZ-tYemfogSmv7Ws5PQ"), one.copyOf(16), one.copyOfRange(21, one.size))
        assertEquals("I am the walrus", plain.decodeToString())
        val two = b64("uNCkWiNYzKTnBN9ji3-qWAAAABkCYTHOG8chz_gnvgOqdGYovxyjuqRyJFjEDyoF1Fvkj6hQPdPHI51OEUKEpgz3SsLWIqS_uA")
        val firstRecord = two.copyOfRange(23, 23 + 25)
        val refused = rejection { Aes128Gcm.open(b64("BO3ZVPxUlnLORbVGMpbT1Q"), two.copyOf(16), firstRecord) }
        assertEquals(Reason.PADDING, refused, "a record that is not the last one (delimiter 1) is refused")
    }

    @Test fun `every flipped bit of the RFC message is refused`() {
        for (bit in 0 until rfc.body.size * 8) {
            assertNotNull(rejection { WebPush.decrypt(flip(rfc.body, bit), rfc.receiver, rfc.auth) }, "bit $bit")
        }
    }

    @Test fun `every flipped bit of the auth secret is refused`() {
        for (bit in 0 until 128) {
            assertEquals(Reason.TAG, rejection { WebPush.decrypt(rfc.body, rfc.receiver, flip(rfc.auth, bit)) })
        }
    }

    @Test fun `every truncation and every extension is refused`() {
        for (n in 0 until rfc.body.size) {
            assertNotNull(rejection { WebPush.decrypt(rfc.body.copyOf(n), rfc.receiver, rfc.auth) }, "$n")
        }
        assertEquals(Reason.TAG, rejection { WebPush.decrypt(rfc.body + 0, rfc.receiver, rfc.auth) })
        assertEquals(Reason.SIZE, rejection { WebPush.decrypt(rfc.body + ByteArray(4096), rfc.receiver, rfc.auth) })
    }

    @Test fun `another phone's key is refused`() =
        assertEquals(Reason.TAG, rejection { WebPush.decrypt(rfc.body, SoftwareKey.generate(), rfc.auth) })

    @Test fun `random bytes never throw anything but a rejection`() {
        val random = Random(8291)
        repeat(3000) {
            val body = ByteArray(random.nextInt(4200)).also(random::nextBytes)
            if (it % 2 == 0 && body.size > 86) rfc.body.copyInto(body, 0, 0, 86)
            assertNotNull(rejection { WebPush.decrypt(body, rfc.receiver, rfc.auth) })
        }
    }

    @Test fun `bad points are refused`() {
        val off = rfc.asPublic.clone().also { it[64] = (it[64] + 1).toByte() }
        val compressed = rfc.asPublic.clone().also { it[0] = 2 }
        val tooBig = byteArrayOf(4) + ByteArray(32) { -1 } + rfc.asPublic.copyOfRange(33, 65)
        val zero = byteArrayOf(4) + ByteArray(64)
        for (p in listOf(off, compressed, tooBig, zero, rfc.asPublic.copyOf(64), ByteArray(0))) {
            assertEquals(Reason.POINT, rejection { P256.publicKey(p) })
        }
        assertEquals(Reason.POINT, rejection { PushTarget(off, rfc.auth) })
        assertEquals(Reason.SIZE, rejection { PushTarget(rfc.uaPublic, rfc.auth.copyOf(15)) })
    }

    /** Points on the curve (y = 5, and x = 0), then the same points with p added to that coordinate. */
    @Test fun `coordinates that are not reduced are refused`() {
        fun point(x: String, y: String) = java.util.HexFormat.of().parseHex("04$x$y")
        val x = "d7325d7646cd60d80a92738ceb345f844cffaf35841022cab176f692de8de1d7"
        val y = "66485c780e2f83d72433bd5d84a06bb6541c2af31dae871728bf856a174f93f4"
        val zeros = "0".repeat(63)
        P256.publicKey(point(x, zeros + "5"))
        P256.publicKey(point(zeros + "0", y))
        val yPlusP = "ffffffff00000001000000000000000000000001000000000000000000000004"
        val xPlusP = "ffffffff00000001000000000000000000000000ffffffffffffffffffffffff"
        assertEquals(Reason.POINT, rejection { P256.publicKey(point(x, yPlusP)) })
        assertEquals(Reason.POINT, rejection { P256.publicKey(point(xPlusP, y)) })
    }

    /** The point is checked before our private key is used with it. */
    @Test fun `a message with a point off the curve is refused as such`() {
        val bad = rfc.body.clone().also { it[85] = (it[85] + 1).toByte() }
        assertEquals(Reason.POINT, rejection { WebPush.decrypt(bad, rfc.receiver, rfc.auth) })
    }

    @Test fun `a failing key store is a rejection, not a crash`() {
        for (failure in listOf(java.security.ProviderException(), java.security.InvalidKeyException())) {
            val broken = object : ReceiverKey {
                override val point = rfc.uaPublic
                override fun agree(peer: java.security.PublicKey) = throw failure
            }
            assertEquals(Reason.KEY, rejection { WebPush.decrypt(rfc.body, broken, rfc.auth) })
        }
    }

    @Test fun `padding bytes other than zero, or no delimiter, are refused`() {
        val keys = Aes128Gcm.keys(rfc.ikm, rfc.salt)
        fun record(vararg p: Int) = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.key, "AES"), GCMParameterSpec(128, keys.nonce))
            doFinal(ByteArray(p.size) { p[it].toByte() })
        }
        fun open(vararg p: Int) = WebPush.decrypt(rfc.body.copyOf(86) + record(*p), rfc.receiver, rfc.auth)
        assertArrayEquals(byteArrayOf(7), open(7, 2, 0, 0))
        assertArrayEquals(byteArrayOf(), open(2))
        assertArrayEquals(byteArrayOf(7, 0), open(7, 0, 2))
        assertEquals(Reason.PADDING, rejection { open(7, 1, 0) })
        assertEquals(Reason.PADDING, rejection { open(0, 0, 0) })
        assertEquals(Reason.PADDING, rejection { open(7, 2, 0, 3) })
    }

    @Test fun `sizes on the wire are only the fixed ones`() {
        for (n in 0..WebPush.MAX_PLAINTEXT step 7) {
            val plain = ByteArray(n) { (it and 3).toByte() }
            val body = WebPush.encrypt(plain, rfc.target)
            assertEquals(listOf(512, 1024, 2048, 4096).first { it >= n + 103 }, body.size)
            assertArrayEquals(plain, WebPush.decrypt(body, rfc.receiver, rfc.auth))
        }
        for ((n, size) in listOf(409 to 512, 410 to 1024, 921 to 1024, 922 to 2048, 1945 to 2048, 1946 to 4096, 3993 to 4096)) {
            assertEquals(size, WebPush.encrypt(ByteArray(n), rfc.target).size)
        }
        assertEquals(Reason.SIZE, rejection { WebPush.encrypt(ByteArray(3994), rfc.target) })
    }

    @Test fun `the same message twice shares nothing`() {
        val a = WebPush.encrypt(rfc.plaintext, rfc.target)
        val b = WebPush.encrypt(rfc.plaintext, rfc.target)
        assertFalse(a.copyOf(16).contentEquals(b.copyOf(16)), "salt")
        assertFalse(a.copyOfRange(21, 86).contentEquals(b.copyOfRange(21, 86)), "ephemeral key")
        assertFalse(a.copyOfRange(86, 512).contentEquals(b.copyOfRange(86, 512)), "ciphertext")
        assertFalse(String(a, Charsets.ISO_8859_1).contains("watermelon"))
    }

    @Test fun `messages from Node's implementation decrypt`() {
        val text = javaClass.getResource("/node-vectors.json")!!.readText()
        val all = Json.parseToJsonElement(text).jsonArray.map { it.jsonObject }
        assertEquals(4, all.size)
        for (v in all) {
            fun f(name: String) = b64(v.getValue(name).jsonPrimitive.content)
            val plain = WebPush.decrypt(f("body"), keyOf(f("uaPrivate"), f("uaPublic")), f("auth"))
            assertArrayEquals(f("plain"), plain)
            assertEquals(f("body").size - 103 - plain.size, v.getValue("pad").jsonPrimitive.int)
        }
    }

    private fun flip(bytes: ByteArray, bit: Int) =
        bytes.clone().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl bit % 8)).toByte() }

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
}
