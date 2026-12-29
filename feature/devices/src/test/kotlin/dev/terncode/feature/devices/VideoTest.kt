package dev.terncode.feature.devices

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoTest {
    private fun b(vararg i: Int) = ByteArray(i.size) { i[it].toByte() }

    @Test
    fun `units of a stream with start codes`() {
        val s = b(0, 0, 0, 1, 0x67, 1, 2, 0, 0, 1, 0x68, 3, 0, 0, 0, 1, 0x65, 9, 9)
        assertEquals(listOf(7, 8, 5), Annex.units(s).map { Annex.typeOf(s, it) })
        val setup = assertNotNull(Annex.setup(s)).let { Annex.setup(s)!! }
        assertArrayEquals(b(0, 0, 0, 1, 0x67, 1, 2), setup.sps)
        assertArrayEquals(b(0, 0, 0, 1, 0x68, 3), setup.pps)
        assertTrue(Annex.hasKey(s))
        assertNull(Annex.setup(b(0, 0, 1, 0x41, 1)))
    }

    @Test
    fun `an emulator's message, with and without its head`() {
        val p = Semu.packet(b(0x53, 0x45, 0x4d, 0x55, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 7, 0, 0, 1, 0x65, 1))
        assertTrue(p.isKey)
        assertEquals(7, p.pts)
        assertArrayEquals(b(0, 0, 1, 0x65, 1), p.bytes)
        val plain = Semu.packet(b(0, 0, 1, 0x41, 1))
        assertFalse(plain.isKey)
        assertEquals(-1, plain.pts)
    }

    @Test
    fun `a simulator's stream in pieces`() {
        val description = b(1, 0x64, 0, 0x1f, 0xff, 0xe1, 0, 2, 0x67, 5, 1, 0, 1, 0x68)
        val whole = b(0, 0, 0, description.size + 1, 1) + description + b(0, 0, 0, 8, 2, 0, 0, 0, 3, 0x65, 1, 2, 0, 0, 0, 1, 9)
        val avcc = Avcc()
        val got = ArrayList<Avcc.Part>()
        for (x in whole) got += avcc.push(byteArrayOf(x), 1)!!
        assertEquals(listOf(1, 2, 9), got.map { it.kind })
        val setup = Annex.ofDescription(got[0].bytes)!!
        assertArrayEquals(b(0, 0, 0, 1, 0x67, 5), setup.sps)
        assertArrayEquals(b(0, 0, 0, 1, 0x68), setup.pps)
        assertEquals(4, Annex.lengthBytes(got[0].bytes))
        assertArrayEquals(b(0, 0, 0, 1, 0x65, 1, 2), Annex.ofLengths(got[1].bytes, 4))
        // Nothing that is told by a stream makes room for more than it may.
        assertNull(Avcc().push(b(0x7f, 0xff, 0xff, 0xff), 4))
        assertNull(Annex.ofLengths(b(0, 0, 0, 9, 1), 4))
        assertNull(Annex.ofDescription(b(1, 2, 3)))
    }

    @Test
    fun `touches on a turned screen, words in parts`() {
        assertEquals(0.25f to 0.9f, Turn.raw("landscape_left", 0.1f, 0.25f))
        assertEquals(0.1f to 0.25f, Turn.raw("portrait", 0.1f, 0.25f))
        val text = "é".repeat(200) + "\uD83D\uDE00".repeat(80)
        val parts = Turn.parts(text, 300)
        assertEquals(text, parts.joinToString(""))
        assertTrue(parts.all { it.toByteArray().size <= 300 })
    }

    @Test
    fun `the machine's words`() {
        val s = DevicesState.of(Json.parseToJsonElement("""{"hostStatus":"ready","hosts":[{"id":"local","label":"This machine","kind":"local","platforms":[{"platform":"ios","available":false,"reason":"No Xcode"}]}],"simlockHosts":[{"id":"s","label":"Lab","kind":"simlock","platforms":[]}],"hostStatuses":{"local":{"status":"ready"}},"devices":[{"hostId":"local","id":"emulator-5554","platform":"android","name":"Pixel","version":"15","booted":true,"physical":false},{"hostId":"s","id":"x","platform":"android","name":"Leased","version":"","booted":true,"physical":false}],"sessions":[{"threadId":"t","hostId":"local","deviceId":"emulator-5554","platform":"android"}]}"""))
        assertTrue(s.isOn)
        assertEquals(listOf("local/emulator-5554", "s/x"), s.devices.map { it.key })
        assertEquals(listOf(false, true), s.devices.map { it.only })
        assertEquals(listOf("t" to "local/emulator-5554"), s.open)
        assertEquals(listOf("No Xcode"), s.hosts[0].why)
    }
}
