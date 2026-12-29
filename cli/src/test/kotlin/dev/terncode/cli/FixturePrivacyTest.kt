package dev.terncode.cli

import java.io.File
import java.net.InetAddress
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** No fixture may carry this PC's name, the user's folders or a credential. */
class FixturePrivacyTest {
    private val root = File(checkNotNull(System.getProperty("tern.root")))

    @Test
    fun `fixtures hold nothing of this machine`() {
        val home = System.getProperty("user.home")
        // The machine name as a word: a build box named "boxes" is not in "checkboxes".
        val host = Regex("\\b${Regex.escape(InetAddress.getLocalHost().hostName)}\\b", RegexOption.IGNORE_CASE)
        val forbidden = listOf(home, home.replace('\\', '/'), home.replace("\\", "\\\\"), home.replace("\\", "\\\\\\\\"), "\\.t3\\\\projects")
        val credential = Regex("""wsTicket=(?!scrubbed)|"access_token\W{1,4}:\W{1,4}(?!scrubbed)[A-Za-z0-9]|Bearer [A-Za-z0-9._-]{20}""")
        var files = 0
        root.resolve("fixtures").walkTopDown().filter { it.isFile }.forEach { file ->
            val text = file.readText()
            for (word in forbidden) assertFalse(text.contains(word, ignoreCase = true)) { "${file.name} contains a name or path of this machine" }
            assertFalse(host.containsMatchIn(text)) { "${file.name} contains the name of this machine" }
            assertFalse(credential.containsMatchIn(text)) { "${file.name} contains a credential" }
            files++
        }
        assertTrue(files > 20)
    }

    @Test
    fun `the scrubber removes names, paths and credentials in every escaping`() {
        val home = System.getProperty("user.home")
        val host = InetAddress.getLocalHost().hostName
        val scrubber = Scrubber(Path.of(home, "projects", "tern"), listOf("s3cret"))
        val twice = home.replace("\\", "\\\\\\\\")
        val dirty = """{"a":"${home.replace("\\", "\\\\")}\\x","b":"$twice","c":"$host.local","username":"someone","ticket":"abc","d":"s3cret","e":"${home.replace('\\', '/')}/y"}"""
        val clean = scrubber.clean(dirty)
        for (bad in listOf(host, "someone", "abc", "s3cret", File(home).name + "\\", File(home).name + "/")) assertFalse(bad in clean) { clean }
    }

    @Test
    fun `sizes are UTF-8 bytes`() {
        for (s in listOf("abc", "Über", "海鸥", "🐦x", "")) assertEquals(s.toByteArray().size, utf8Size(s))
    }

    @Test
    fun `only the isolated server is accepted`() {
        requireSandbox("http://127.0.0.1:4783")
        for (bad in listOf("http://127.0.0.1:9", "http://localhost:4783", "https://127.0.0.1:4783", "http://example.invalid:4783"))
            assertTrue(runCatching { requireSandbox(bad) }.isFailure, bad)
    }
}
