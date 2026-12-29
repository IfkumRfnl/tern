package dev.terncode.live

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LinkPathsTest {
    @Test
    fun `a path from home or above the folder leads to its file`() {
        assertEquals("/home/ada/notes.md", LinkPaths.resolve("~/notes.md", "/home/ada/work/app", null))
        assertEquals("/data/ada/notes.md", LinkPaths.resolve("~/notes.md", "/srv/app", "/data/ada"))
        assertEquals("C:\\Users\\Ada\\a\\b.md", LinkPaths.resolve("~/a/b.md", "c:\\work", "C:\\Users\\Ada"))
        assertNull(LinkPaths.resolve("~/notes.md", "/srv/app", null))
        assertEquals("/srv/lib/x.kt", LinkPaths.resolve("../lib/x.kt", "/srv/app", null))
        assertEquals("c:\\lib\\x.kt", LinkPaths.resolve("../lib/x.kt", "c:\\work", null))
        assertEquals("x.kt", LinkPaths.resolve("src/../x.kt", "/srv/app", null))
        assertNull(LinkPaths.resolve("../../../x.kt", "/srv/app", null))
        assertEquals("src/x.kt", LinkPaths.resolve("src/x.kt", "/srv/app", null))
    }

    @Test
    fun `the folders an agent went into come from its commands, the latest first`() {
        val commands = listOf(
            "cd /srv/one && ls", "echo 'cd /srv/quoted' # cd /srv/comment", "bash -lc \"cd /srv/two; npm test\"", "cd -P -- ~/three", "cd \$HOME/x && cd -", "cat <<EOF\ncd /srv/data\nEOF", "cd /srv/app", "cd",
        )
        assertEquals(listOf("/home/ada", "/home/ada/three", "/srv/two", "/srv/one"), LinkPaths.folders(commands, "/srv/app", "/home/ada"))
    }

    @Test
    fun `a link's diff is that of the latest turn that surely changed the file`() {
        fun turn(n: Int, vararg files: String, cut: Boolean = false) = LinkPaths.Turn(n, files.toList(), cut)
        val turns = listOf(turn(1, "src/A.kt"), turn(2, "src/A.kt", "lib/B.kt", "src/B.kt"), turn(3, "c.md"))
        fun of(link: String, all: List<LinkPaths.Turn> = turns) = LinkPaths.changedIn(all, link)?.let { it.first.number to it.second }
        assertEquals(2 to "src/A.kt", of("./src/A.kt"))
        assertEquals(2 to "src/A.kt", of("A.kt"))
        assertNull(of("B.kt"))
        assertNull(of("other/A.kt"))
        assertNull(of("A.kt", turns + turn(4, "d.md", cut = true)))
    }

    @Test
    fun `a name that two projects have opens neither, and the same file listed twice is one`() {
        fun found(root: String, vararg paths: String) = FoundIn(root, paths.map { FoundEntry(it, true) })
        val own = found("/srv/app")
        assertEquals("/srv/lib/src/Net.kt", FileLinks.pickAcross("Net.kt", listOf(own, found("/srv/lib", "src/Net.kt"))))
        assertEquals("/srv/lib/src/Net.kt", FileLinks.pickAcross("src/Net.kt", listOf(own, found("/srv/lib", "src/Net.kt"), found("/srv", "lib/src/Net.kt"))))
        assertNull(FileLinks.pickAcross("Net.kt", listOf(own, found("/srv/lib", "src/Net.kt"), found("/srv/web", "a/net.kt"))))
        assertNull(FileLinks.pickAcross("src/Net.kt", listOf(own, found("/srv/lib", "src/Net.kt"), found("/srv/web", "src/Net.kt"))))
    }

    @Test
    fun `on Windows a path is found whatever its case, a name is not`() {
        val entries = listOf(FoundEntry("apps/Web/Main.ts", true))
        assertEquals("apps/Web/Main.ts", FileLinks.pickAnyCase("web/main.ts", "C:\\work", entries))
        assertNull(FileLinks.pickAnyCase("web/main.ts", "/srv/work", entries))
        assertNull(FileLinks.pickAnyCase("main.ts", "C:\\work", entries))
    }
}
