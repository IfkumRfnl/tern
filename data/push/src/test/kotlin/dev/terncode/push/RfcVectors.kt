package dev.terncode.push

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64

internal fun b64(s: String): ByteArray = Base64.getUrlDecoder().decode(s)
internal fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)

/** RFC 8291 section 5 and appendix A. Checked against an independent implementation in src/test/oracle/webpush.mjs. */
internal object Rfc8291 {
    val plaintext = b64("V2hlbiBJIGdyb3cgdXAsIEkgd2FudCB0byBiZSBhIHdhdGVybWVsb24")
    val auth = b64("BTBZMqHH6r4Tts7J_aSIgg")
    val uaPublic = b64("BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4")
    val uaPrivate = b64("q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94")
    val asPublic = b64("BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8")
    val asPrivate = b64("yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw")
    val salt = b64("DGv6ra1nlYgDCS1FRnbzlw")
    val ecdhSecret = b64("kyrL1jIIOHEzg3sM2ZWRHDRB62YACZhhSlknJ672kSs")
    val ikm = b64("S4lYMb_L0FxCeq0WhDx813KgSYqU26kOyzWUdsXYyrg")
    val prk = b64("09_eUZGrsvxChDCGRCdkLiDXrReGOEVeSCdCcPBSJSc")
    val cek = b64("oIhVW04MRdy2XN9CiKLxTg")
    val nonce = b64("4h_95klXJ5E_qnoN")
    val body = b64(
        "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_" +
            "yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN",
    )
    val receiver = keyOf(uaPrivate, uaPublic)
    val sender = keyOf(asPrivate, asPublic)
    val target = PushTarget(uaPublic, auth)
}

private val PKCS8 = BigInteger("3041020100301306072a8648ce3d020106082a8648ce3d030107042730250201010420", 16).toByteArray()

internal fun keyOf(raw: ByteArray, point: ByteArray): SoftwareKey {
    val private = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(PKCS8 + raw))
    return SoftwareKey(KeyPair(P256.publicKey(point), private))
}

internal fun rejection(block: () -> Unit): PushRejected.Reason? =
    try { block(); null } catch (e: PushRejected) { e.reason }
