package dev.terncode.feature.browser

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PdfAssetTest {
    /** Only the machine's own PDF assets open in the phone's viewer: another site may serve a page at the same path. */
    @Test
    fun `a loopback asset PDF opens and others do not`() {
        val pdf = pdfAsset("http://127.0.0.1:3000/api/assets/a%20b/report.pdf?token=x%2By&exp=1")!!
        assertEquals("/api/assets/a%20b/report.pdf", pdf.path)
        assertEquals(mapOf("token" to "x+y", "exp" to "1"), pdf.query)
        assertNull(pdfAsset("https://example.com/api/assets/report.pdf"))
        assertNull(pdfAsset("http://localhost:3000/docs/report.pdf"))
        assertNull(pdfAsset("file:///api/assets/report.pdf"))
    }
}
