package dev.terncode.markdown

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which file a written picture makes the machine read: never a network share outside the project, never a guessed path. */
class MediaSourcesTest {
    @Test
    fun `a network path outside the project is never loaded`() {
        // Loading one makes Windows sign in to that host with the user's credentials.
        for (source in listOf("file://attacker.test/share/cat.jpg", "\\\\attacker.test\\share\\cat.jpg", "//attacker.test/cat.jpg", "\\\\server\\other\\cat.jpg")) {
            assertTrue(MediaSources.resolve(source, "\\\\server\\share\\project") !is MediaSource.Host, source)
        }
        assertNull(MediaSources.resolve("a.png", null), "relative with no workspace")
        assertNull(MediaSources.resolve("javascript:alert(1)", "/repo"))
        assertNull(MediaSources.resolve("~/a.png", "/repo"))
    }

    @Test
    fun `a relative picture is the workspace's file, without its line`() {
        val relative = MediaSources.resolve("shots/a%20b.png?v=2#x", "/repo") as MediaSource.Host
        assertEquals("/repo/shots/a b.png", relative.path)
        assertTrue(relative.relative)
        assertEquals("C:\\repo\\img\\a.png", (MediaSources.resolve("img/a.png", "C:\\repo") as MediaSource.Host).path)
        assertEquals("/tmp/frame#one.png", (MediaSources.resolve("/tmp/frame%23one.png:12", "/repo") as MediaSource.Host).path)
        assertNull(MediaSources.resolve("tone.wav", "/repo"), "audio is no picture")
    }

    @Test
    fun `nothing malformed throws`() {
        for (bad in listOf("%", "100%", "%zz", "%C3", "file:", "file://", "<>", "data:", "https://", "\uD800.png")) MediaSources.resolve(bad, "/repo")
        assertEquals("%C3", MediaSources.decode("%C3"))
        assertNull(MediaSources.displaySize(Float.NaN, 10f, 360f))
        assertNull(MediaSources.displaySize(10f, 0f, 360f))
    }
}
