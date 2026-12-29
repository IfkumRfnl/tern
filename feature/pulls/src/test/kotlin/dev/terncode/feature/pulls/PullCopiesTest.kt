package dev.terncode.feature.pulls

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PullCopiesTest {
    private val dir: File = Files.createTempDirectory("copies").toFile()

    @Test
    fun `each pull request gets back its own copy, and a broken one is none`() {
        val copies = PullCopies(dir)
        val seven = PullKey("e1", "p", "github.com", "acme/rocket", 7)
        val eight = seven.copy(number = 8)
        copies.write(seven, Json.parseToJsonElement("""{"title":"Seven"}""").jsonObject)
        copies.write(eight, Json.parseToJsonElement("""{"title":"Eight"}""").jsonObject)
        assertEquals("\"Seven\"", copies.read(seven)?.get("title").toString())
        assertNull(copies.read(seven.copy(environmentId = "e2")), "another machine's is not this one's")
        dir.listFiles()!!.forEach { it.writeText("{not json") }
        assertNull(copies.read(eight))
    }

    @Test
    fun `copies stay bounded and the storage control clears them all`() {
        val copies = PullCopies(dir)
        val key = PullKey("e1", "p", "github.com", "acme/rocket", 7)
        val big = Json.parseToJsonElement("""{"pages":["${"x".repeat(PullCopies.CHANGE_CHARS)}"]}""").jsonObject
        copies.changes.write(key, big)
        assertNull(copies.changes.read(key), "an answer over the bound is not kept")
        repeat(PullCopies.CHANGES + 3) { copies.changes.write(key.copy(number = it), Json.parseToJsonElement("""{"pages":["a"]}""").jsonObject) }
        assertEquals(PullCopies.CHANGES, File(dir, "changes").listFiles()!!.size)
        copies.write(key, Json.parseToJsonElement("""{"title":"Seven"}""").jsonObject)
        copies.clear()
        assertEquals(0L, copies.bytes())
        assertNull(copies.changes.read(key.copy(number = 1)))
    }
}
