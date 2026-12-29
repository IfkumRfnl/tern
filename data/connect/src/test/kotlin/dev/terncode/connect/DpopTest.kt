package dev.terncode.connect

import dev.terncode.connect.fake.ProofChecker
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

class DpopTest {
    private val key = SoftwareProofKey.generate()
    private val now = 1_800_000_000L
    private val proofs = DpopProofs(key, ServerClock { now * 1000 + 999 })
    private val token = "Kz~8mXK1EalYznwH-LC-1fBAo.4Ljp~zsPE_NeO.gxU"

    @Test
    fun `RFC 7638 section 3_1 thumbprint`() {
        val n = "0vx7agoebGcQSuuPiLJXZptN9nndrQmbXEps2aiAFbWhM78LhWx4cbbfAAtVT86zwu1RK7aPFFxuhDR1L6tSoc_BJECPebWKRXjBZCiFV4n3oknjhMstn6" +
            "4tZ_2W-5JsGY4Hc5n9yBXArwl93lqt7_RN5w6Cf0h4QyQ5v-65YGjQR0_FDW2QvzqY368QQMicAtaSqzs8KJZgnYb9c7d0zgdAZHzu6qMQvRL5hajrn1n9" +
            "1CbOpbISD08qNLyrdkt-bFTWhAI4vMQFh6WeZu0fM4lFd2NcRwr3XPksINHaQ-G_xBniIqbw0Ls1jF44-csFCur-kEgU8awapJzKnqDKgw"
        assertEquals("NzbLsXh8uDCcd-6MNwXF4W_7noWXFZAfHkxZsRGC9Xs", JwkThumbprint.of(mapOf("n" to n, "kty" to "RSA", "e" to "AQAB")))
    }

    @Test
    fun `RFC 9449 figure 2 key and figure 9 thumbprint`() {
        val rfc = P256PublicKey(base64UrlDecode("l8tFrhx-34tV3hRICRDY9zCkDlpBhF42UQUfWVAWBFs"), base64UrlDecode("9VE4jf_Ok_o64zbTTlcuNJajHmt6v9TDVrU0CdvGRDA"))
        assertEquals("0ZcOCORZNYy-DWpqq30jZyJGHTN0d2HglBV3uiguA4I", rfc.thumbprint)
    }

    @Test
    fun `RFC 9449 figure 13 access token hash`() {
        assertEquals("fUHyO2r2Z3DZ53EsNrWBb0xWXoaNy59IiKCAqksmQEo", base64Url(sha256(token)))
    }

    @Test
    fun `the checker the fakes use accepts RFC 9449's proofs and refuses them changed`() {
        val checker = ProofChecker { 1_562_262_616 }
        assertNull(checker.check(FIGURE_2, "POST", "https://server.example.com/token", consume = false).failure)
        assertNull(checker.check(FIGURE_12, "GET", "https://resource.example.org/protectedresource", token, "0ZcOCORZNYy-DWpqq30jZyJGHTN0d2HglBV3uiguA4I").failure)
        assertEquals("replay", checker.check(FIGURE_12, "GET", "https://resource.example.org/protectedresource", token).failure)
        assertEquals("invalid_proof", checker.check(FIGURE_2.dropLast(2) + "AA", "POST", "https://server.example.com/token").failure)
        assertEquals("request_mismatch", checker.check(FIGURE_2, "POST", "https://server.example.com/other").failure)
        assertEquals("token_mismatch", checker.check(FIGURE_2, "POST", "https://server.example.com/token", token).failure)
        assertEquals("time_window", ProofChecker { 1_562_262_917 }.check(FIGURE_2, "POST", "https://server.example.com/token").failure)
    }

    @Test
    fun `our proofs verify, with and without a token`() {
        val checker = ProofChecker { now }
        repeat(200) { i ->
            val url = "https://relay.example.invalid/v1/environments/env-$i/connect"
            assertNull(checker.check(proofs.create("POST", "$url?secret=1#f".toHttpUrl()).reveal(), "POST", url).failure)
            assertNull(checker.check(proofs.create("POST", url.toHttpUrl(), Secret("t$i")).reveal(), "POST", url, "t$i", key.publicKey.thumbprint).failure)
        }
    }

    @Test
    fun `T3's own verifier accepts our proofs and refuses wrong ones`() {
        val cases = buildJsonArray {
            fun case(proof: Secret, method: String, url: String, at: Long = now, token: String? = null, thumbprint: String = key.publicKey.thumbprint) =
                add(buildJsonObject { put("proof", proof.reveal()); put("method", method); put("url", url); put("now", at); put("token", token); put("thumbprint", thumbprint) })
            repeat(100) {
                val url = "https://relay.example.invalid/v1/environments/env-$it/connect"
                case(proofs.create("POST", url.toHttpUrl(), Secret("token-$it")), "POST", url, token = "token-$it")
            }
            case(proofs.create("POST", "https://Host.example.invalid:443/oauth/token".toHttpUrl()), "POST", "https://host.example.invalid/oauth/token")
            case(proofs.create("GET", "https://host.example.invalid:8443".toHttpUrl()), "GET", "https://host.example.invalid:8443?x=1")
            case(proofs.create("GET", "https://a.example.invalid/x".toHttpUrl()), "POST", "https://a.example.invalid/x")
            case(proofs.create("GET", "https://a.example.invalid/x".toHttpUrl()), "GET", "https://b.example.invalid/x")
            case(proofs.create("GET", "https://a.example.invalid/x".toHttpUrl()), "GET", "https://a.example.invalid/x", token = "t")
            case(proofs.create("GET", "https://a.example.invalid/x".toHttpUrl()), "GET", "https://a.example.invalid/x", at = now + 301)
            case(proofs.create("GET", "https://a.example.invalid/x".toHttpUrl()), "GET", "https://a.example.invalid/x", thumbprint = "other")
        }
        val results = oracle(cases)
        val (good, bad) = results.take(102) to results.drop(102)
        assertTrue(good.all { it["ok"] == JsonPrimitive(true) && it.string("thumbprint") == key.publicKey.thumbprint && it.string("approval") == key.publicKey.approvalCode }) { "$good" }
        assertEquals(listOf("method_mismatch", "url_mismatch", "access_token_hash_mismatch", "time_window", "key_mismatch"), bad.map { it["code"]?.jsonPrimitive?.content })
    }

    @Test
    fun `T3's approval code for many keys`() {
        val keys = List(60) { SoftwareProofKey.generate() }
        val results = oracle(buildJsonArray {
            keys.forEach { k ->
                add(buildJsonObject { put("proof", DpopProofs(k, ServerClock { now * 1000 }).create("GET", "https://a.example.invalid/x".toHttpUrl()).reveal())
                    put("method", "GET"); put("url", "https://a.example.invalid/x"); put("now", now) })
            }
        })
        assertEquals(keys.map { it.publicKey.approvalCode }, results.map { it.string("approval") })
    }

    @Test
    fun `a proof is used once, holds no private part, and names no query`() {
        val url = "https://a.example.invalid/ws?wsTicket=abc".toHttpUrl()
        val one = proofs.create("GET", url).reveal()
        assertNotEquals(one, proofs.create("GET", url).reveal())
        val (header, payload) = one.split(".").take(2).map { Json.parseToJsonElement(String(base64UrlDecode(it))).jsonObject }
        assertEquals(setOf("kty", "crv", "x", "y"), header.getValue("jwk").jsonObject.keys)
        assertEquals(setOf("htm", "htu", "iat", "jti"), payload.keys)
        assertFalse("wsTicket" in payload.toString())
        assertEquals(now.toString(), payload.getValue("iat").jsonPrimitive.content)
    }

    @Test
    fun `DER signatures of every length become 64 bytes, broken ones are refused`() {
        fun der(r: ByteArray, s: ByteArray) = byteArrayOf(0x30, (4 + r.size + s.size).toByte(), 2, r.size.toByte()) + r + byteArrayOf(2, s.size.toByte()) + s
        val top = byteArrayOf(0) + ByteArray(32) { 0xff.toByte() }
        assertEquals("00".repeat(31) + "01" + "ff".repeat(32), EcdsaDer.toRaw(der(byteArrayOf(1), top)).joinToString("") { "%02x".format(it) })
        assertEquals("00".repeat(30) + "0102" + "00".repeat(31) + "7f", EcdsaDer.toRaw(der(byteArrayOf(1, 2), byteArrayOf(0x7f))).joinToString("") { "%02x".format(it) })
        val ok = der(byteArrayOf(1, 2), byteArrayOf(3, 4))
        val wrongTag = ok.copyOf().also { it[0] = 0x31 }
        for (broken in listOf(ok.copyOf(ok.size - 1), ok.copyOf(ok.size + 1), wrongTag, der(byteArrayOf(-1), byteArrayOf(1)), ByteArray(10), ByteArray(0)))
            assertTrue(runCatching { EcdsaDer.toRaw(broken) }.isFailure)
    }

    @Test
    fun `a saved key is the same key`() {
        val again = SoftwareProofKey.import(key.export())
        assertEquals(key.publicKey.thumbprint, again.publicKey.thumbprint)
        val proof = DpopProofs(again, ServerClock { now * 1000 }).create("GET", "https://a.example.invalid/x".toHttpUrl()).reveal()
        assertNull(ProofChecker { now }.check(proof, "GET", "https://a.example.invalid/x", thumbprint = key.publicKey.thumbprint).failure)
    }

    private fun oracle(cases: JsonArray): List<JsonObject> {
        val node = File(System.getProperty("tern.node"))
        val shared = File(System.getProperty("tern.oracle"))
        assumeTrue(node.exists() && File(shared, "node_modules").exists(), "T3's code is not staged: tools/oracle/setup.ps1")
        val builder = ProcessBuilder(node.path, "--max-old-space-size=256", System.getProperty("tern.oracle.script"), shared.path)
        builder.environment().keys.removeIf { it.startsWith("T3CODE_") || it.startsWith("CLAUDE") || it == "NODE_OPTIONS" }
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        val process = builder.start()
        process.outputStream.use { it.write(cases.toString().toByteArray()) }
        val text = process.inputStream.readBytes().decodeToString()
        assertTrue(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "oracle failed" }
        return (Json.parseToJsonElement(text) as JsonArray).map { it.jsonObject }
    }

    private companion object {
        const val HEADER = "eyJ0eXAiOiJkcG9wK2p3dCIsImFsZyI6IkVTMjU2IiwiandrIjp7Imt0eSI6IkVDIiwieCI6Imw4dEZyaHgtMzR0VjNoUklDUkRZOXpDa0RscEJoRjQyVVFVZldWQVdCR" +
            "nMiLCJ5IjoiOVZFNGpmX09rX282NHpiVFRsY3VOSmFqSG10NnY5VERWclUwQ2R2R1JEQSIsImNydiI6IlAtMjU2In19"
        const val FIGURE_2 = "$HEADER.eyJqdGkiOiItQndDM0VTYzZhY2MybFRjIiwiaHRtIjoiUE9TVCIsImh0dSI6Imh0dHBzOi8vc2VydmVyLmV4YW1wbGUuY29tL3Rva2VuIiwia" +
            "WF0IjoxNTYyMjYyNjE2fQ.2-GxA6T8lP4vfrg8v-FdWP0A0zdrj8igiMLvqRMUvwnQg4PtFLbdLXiOSsX0x7NVY-FNyJK70nfbV37xRZT3Lg"
        const val FIGURE_12 = "$HEADER.eyJqdGkiOiJlMWozVl9iS2ljOC1MQUVCIiwiaHRtIjoiR0VUIiwiaHR1IjoiaHR0cHM6Ly9yZXNvdXJjZS5leGFtcGxlLm9yZy9wcm90ZWN0Z" +
            "WRyZXNvdXJjZSIsImlhdCI6MTU2MjI2MjYxOCwiYXRoIjoiZlVIeU8ycjJaM0RaNTNFc05yV0JiMHhXWG9hTnk1OUlpS0NBcWtzbVFFbyJ9.2oW9RP35yRqzhrtNP86L-Ey71E" +
            "OptxRimPPToA1plemAgR6pxHF8y6-yqyVnmcw6Fy1dqd-jfxSYoMxhAJpLjA"
    }
}
