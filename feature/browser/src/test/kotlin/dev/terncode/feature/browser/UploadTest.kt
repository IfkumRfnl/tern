package dev.terncode.feature.browser

import java.io.File
import java.nio.file.Files
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UploadTest {
    /** T3 serverBrowserStream.ts: `file` parts for what was picked; a form with none cancels the page's picker. */
    @Test
    fun `picked files go as file parts and none as an empty form`() {
        val dir = Files.createTempDirectory("upload").toFile()
        try {
            val a = File(dir, "a").apply { writeText("hello") }
            val body = File(dir, "body")
            multipart(body, "B", listOf("re\"port.txt" to a)) { "text/plain" }
            assertEquals("--B\r\nContent-Disposition: form-data; name=\"file\"; filename=\"report.txt\"\r\nContent-Type: text/plain\r\n\r\nhello\r\n--B--\r\n", body.readText())
            multipart(body, "B", emptyList()) { "x" }
            assertEquals("--B--\r\n", body.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
