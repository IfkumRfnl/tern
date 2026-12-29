package dev.terncode.feature.thread

import dev.terncode.feature.thread.text.FileRefs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** A link or code that names a file is a chip with its name and line, as in T3; the rest stays as it is. */
class FileRefsTest {
    private fun link(href: String) = FileRefs.ofHref(href)?.label
    private fun code(text: String) = FileRefs.ofCode(text)?.label

    @Test
    fun `links to files say the file's name and where in it`() {
        assertEquals("Words.kt", link("feature/thread/text/Words.kt"))
        assertEquals("Words.kt · L12", link("feature/thread/text/Words.kt:12"))
        assertEquals("Words.kt · L12:C3", link("/Users/me/tern/Words.kt:12:3"))
        assertEquals("Words.kt · L12–20", link("src/Words.kt#L12-L20"))
        assertEquals("g.ps1", link("C:\\Users\\Ada\\tern\\scripts\\g.ps1"))
        assertEquals("g.ps1", link("file:///C:/Users/Ada/tern/scripts/g.ps1"))
        assertEquals("My File.md", link("docs/My%20File.md"))
        assertEquals("Makefile", link("Makefile"))
        assertEquals("README.md", link("README.md"))
    }

    @Test
    fun `a link ending in a slash is a folder, and code that does stays code`() {
        assertEquals("patches", link("patches/"))
        assertEquals(true, FileRefs.ofHref("docs/My Folder/")?.folder)
        assertEquals(false, FileRefs.ofHref("docs/a.md")?.folder)
        assertNull(code("patches/"))
    }

    @Test
    fun `web addresses, mail, anchors and cut paths are not files`() {
        assertNull(link("https://github.com/a/b/blob/main/x.kt"))
        assertNull(link("mailto:me@example.com"))
        assertNull(link("#section"))
        assertNull(link("//cdn.example.com/x.js"))
        assertNull(link("src/.../Words.kt"))
        assertNull(link("t3-thread://v1/abc"))
    }

    @Test
    fun `code is a file when it is a path, or a name with a line`() {
        assertEquals("Words.kt", code("feature/thread/text/Words.kt"))
        assertEquals("Words.kt · L40", code("Words.kt:40"))
        assertEquals("run.sh", code("./run.sh"))
        assertEquals("Dockerfile", code("docker/Dockerfile"))
        assertNull(code("Build.ps1"))
        assertNull(code("git status"))
        assertNull(code("https://x.dev/a.js"))
        assertNull(code("a/b"))
    }
}
