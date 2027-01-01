package dev.terncode.live

import java.io.File
import java.net.URL
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** What the app takes for a new version of itself. */
class UpdatesTest {
    @TempDir
    lateinit var directory: Path

    private val apk = "the new app"
    private val sha = "5a1c1ea3ac4d2d8c1b3b5ec9d3e1f8f4a1b2c3d4e5f60718293a4b5c6d7e8f90"
    private var says = ""
    private var sends = apk

    private fun updates(current: Int) = Updates(File(directory.toFile(), "update"), current, WebFetch(
        get = { url: URL ->
            when {
                url.path.endsWith("/latest/download/update.json") -> WebFetch.Fetched("", null, moved = "https://files.example.org/update.json")
                url.path.endsWith("/update.json") -> WebFetch.Fetched("application/octet-stream", says.byteInputStream())
                url.path.endsWith("/v0.2.0/tern-code-0.2.0.dm") -> WebFetch.Fetched("application/octet-stream", "profile".byteInputStream())
                url.path.endsWith("/v0.2.0/tern-code-0.2.0.apk") -> WebFetch.Fetched("application/octet-stream", sends.byteInputStream())
                else -> null
            }
        },
        isPublic = { true },
    ))

    private fun hash(text: String) = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun json(version: String = "0.2.0", code: Int = 200, sha256: String = hash(apk), more: String = "") =
        """{"version":"$version","code":$code,"size":${apk.length},"sha256":"$sha256"$more}"""

    @Test
    fun `what Android compiles comes with the app, and the app comes without it too`() {
        says = json(more = ",\"profile\":{\"size\":7,\"sha256\":\"${hash("profile")}\"}")
        val updates = updates(100)
        assertTrue(updates.ask())
        val file = checkNotNull(updates.load(checkNotNull(updates.known())))
        assertEquals("profile", updates.profile(file)?.readText())
        updates.dropProfiles()
        assertNull(updates.profile(file))
        assertEquals(file, updates.ready(checkNotNull(updates.known())))
        says = json(more = ",\"profile\":{\"size\":7,\"sha256\":\"$sha\"}")
        assertTrue(updates.ask())
        file.delete()
        assertEquals(apk, updates.load(checkNotNull(updates.known()))?.readText())
        assertNull(updates.profile(file), "not what was meant")
    }

    @Test
    fun `a newer version is known, comes whole and is gone once it runs`() {
        says = json()
        val old = updates(100)
        assertNull(old.known())
        assertTrue(old.ask())
        val release = checkNotNull(old.known())
        assertNull(old.ready(release))
        assertEquals(apk, old.load(release)?.readText())
        assertEquals(release, updates(100).known(), "after a restart, without asking")
        val new = updates(200)
        assertNull(new.known())
        assertTrue(new.ask())
        assertTrue(File(directory.toFile(), "update").listFiles().orEmpty().none { it.extension == "apk" })
    }

    @Test
    fun `an app that is not what was said is not kept, and an answer that is not whole changes nothing`() {
        val updates = updates(100)
        says = json(sha256 = sha)
        assertTrue(updates.ask())
        assertNull(updates.load(checkNotNull(updates.known())))
        sends = "$apk and more"
        says = json()
        assertTrue(updates.ask())
        assertNull(updates.load(checkNotNull(updates.known())), "larger than was said")
        val known = updates.known()
        for (bad in listOf("", "<html>", "[]", json(version = "../0.2.0"), json(code = 0), json(sha256 = "ab"))) {
            says = bad
            assertFalse(updates.ask(), bad)
            assertEquals(known, updates.known(), bad)
        }
    }
}
