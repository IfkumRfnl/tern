package dev.terncode.feature.files

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class FilesTest {
    @Test
    fun `a path inside the folder, and one that leads out of it`() {
        val win = Place("e", "C:\\work\\reef", "t")
        assertEquals("src/a.kt", win.inside("c:/work/reef/src/a.kt"))
        assertEquals("src/a.kt", win.inside("./src/b/../a.kt"))
        assertNull(win.inside("C:\\other\\a.kt"))
        assertNull(win.inside("../x"))
        assertEquals("a", Place("e", "/srv/q/", "").inside("/srv/q/a"))
        assertNull(Place("e", "/srv/q", "").inside("/srv/quiet/a"))
        assertEquals("""{"_tag":"media-file","threadId":"t","path":"a.png","disposition":"attachment"}""", win.resource("a.png").toString())
        assertEquals("""{"_tag":"draft-workspace-file","cwd":"/srv","path":"a.png","disposition":"attachment"}""", Place("e", "/srv", "").resource("a.png").toString())
    }

    @Test
    fun `an archive is a tree, folders first and a10 after a2, and a search opens what holds a match`() {
        val tree = zipTree(listOf("a10.txt", "a2.txt", "src/main/java/Élan.kt", "src/main/java/b/C.kt", "doc/").filter { !it.endsWith("/") }.map { ZipItem(it, 1, false) })
        fun rows(closed: Set<String>, q: String) = zipRows(tree, closed, q).map { "${it.depth}${it.node.label}" }
        assertEquals(listOf("0src/main/java", "1b", "2C.kt", "1Élan.kt", "0a2.txt", "0a10.txt"), rows(emptySet(), ""))
        assertEquals(listOf("0src/main/java", "0a2.txt", "0a10.txt"), rows(setOf("src/main/java"), ""))
        assertEquals(listOf("0src/main/java", "1Élan.kt"), rows(setOf("src/main/java"), "elan"))
    }

    @Test
    fun `picked lines are the file's own`() {
        val picks = LinePicks()
        picks.tap(3)
        picks.tap(2)
        assertEquals(listOf("\tb", "c"), linesOf("a\r\n\tb\r\nc\n", picks.range!!))
    }

    @Test
    fun `tables as they are written`() {
        assertEquals(';' to 6, markOf("sep=;\na;b"))
        assertEquals(';' to 0, markOf("a;\"b,c,d\";e"))
        assertEquals(listOf(listOf("a", "b,c", "d\"e"), listOf("", "x\ny", "")), rowsOf("a,\"b,c\",\"d\"\"e\"\r\n,\"x\ny\",\n", ','))
        assertEquals(3, rowsOf("1\n2\n3\n4", ',', most = 3).size)
    }

    @Test
    fun `pieces keep their numbers`() {
        val all = piecesOf((1..95).joinToString("\n"))
        assertEquals(listOf(1, 41, 81), all.map { it.first })
        assertEquals("81", all[2].text.lineSequence().first())
        assertEquals(FileKind.Table, kindOf("x.CSV"))
        assertEquals(FileKind.Code, kindOf("Makefile"))
    }
}
