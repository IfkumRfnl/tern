package dev.terncode.feature.files

import java.nio.charset.Charset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FileTextTest {
    /** T3 filePreview.ts: UTF-8, then GB18030, before a file is called binary; a cut character at the end is dropped. */
    @Test
    fun `a GBK file reads as text and binary does not`() {
        val chinese = "// 你好，世界\nval x = 1\n"
        assertEquals(chinese, decodePreview(chinese.toByteArray(Charset.forName("GBK")), cut = false))
        val utf8 = "héllo ✓".toByteArray()
        assertEquals("héllo ", decodePreview(utf8.copyOf(utf8.size - 1), cut = true))
        assertNull(decodePreview(byteArrayOf(0x50, 0x4b, 0x03, 0x04, 0x00, 0x00), cut = false))
    }
}
