package dev.terncode.design

import com.caverock.androidsvg.SVG
import dev.terncode.design.picture.SvgRaster
import dev.terncode.design.picture.SvgSize
import java.io.File
import java.util.zip.ZipFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The drawing itself needs a phone; what is checked here is the size it is drawn at, that nothing is fetched, and that nothing throws. */
class SvgRasterTest {
    private fun size(svg: String, side: Int = 100_000, density: Float = 2f, grow: Boolean = false): Pair<Int, Int> {
        val root = SvgSize.rootOf(svg)!!
        return SvgSize.pixels(SvgSize.intrinsic(root["width"], root["height"], root["viewBox"]), side, density, 4096f, grow)
    }

    @Test
    fun `an SVG is drawn at the size T3 shows it, within the bounds of other pictures`() {
        // Width and height in units; one of them with the view box's ratio; the view box alone; nothing: T3's 480 by 270 frame.
        assertEquals(192 * 2 to 96 * 2, size("""<svg xmlns="http://www.w3.org/2000/svg" width="2in" height='72pt' stroke-width="9">"""))
        assertEquals(200 to 100, size("""<svg width="100" viewBox="0 0 40 20">"""))
        assertEquals(48 to 48, size("""<svg width="50%" height="50%" viewBox="0,0,24,24">"""))
        assertEquals(960 to 540, size("<svg><rect/></svg>"))
        // A wide one: the shorter side as long as asked, the longer one not past 4096.
        assertEquals(2400 to 600, size("""<svg viewBox="0 0 4000 1000">""", side = 600, density = 3f))
        assertEquals(4096 to 1024, size("""<svg viewBox="0 0 4000 1000">""", density = 3f))
        // A page that shows only it: as large as the page, never past the bound.
        assertEquals(1000 to 1000, size("""<svg viewBox="0 0 24 24">""", side = 1000, grow = true))
        assertTrue(SvgSize.looksLikeSvg("\uFEFF<?xml version=\"1.0\"?>\n<!-- x --><svg viewBox=\"0 0 1 1\"/>".toByteArray()))
        assertTrue(!SvgSize.looksLikeSvg("<?xml version=\"1.0\"?><html/>".toByteArray()) && !SvgSize.looksLikeSvg(byteArrayOf(-119, 80, 78, 71)))
    }

    @Test
    fun `an SVG that names a picture on the web fetches nothing`() {
        // AndroidSVG has no way to the network: none of its classes names java.net. What it would load, ours resolves to nothing.
        val jar = File(SVG::class.java.protectionDomain!!.codeSource.location.toURI())
        val classes = ZipFile(jar).use { zip ->
            zip.entries().toList().filter { it.name.endsWith(".class") }.associate { e -> e.name to zip.getInputStream(e).use { it.readBytes() }.toString(Charsets.ISO_8859_1) }
        }
        assertTrue("com/caverock/androidsvg/SVGParser.class" in classes && "java/io/" in classes.getValue("com/caverock/androidsvg/SVGParser.class"))
        assertEquals(emptyList<String>(), classes.filterValues { "java/net/" in it || "javax/net/" in it || "okhttp" in it }.keys.toList())
        val resolver = SvgRaster.Nowhere
        assertNull(resolver.resolveImage("http://192.0.2.1/x.png"))
        assertNull(resolver.resolveCSSStyleSheet("https://192.0.2.1/x.css"))
        assertNull(resolver.resolveFont("x", 400, "normal"))
        assertTrue(!resolver.isFormatSupported("image/png"))
    }

    @Test
    fun `malformed, huge or hostile SVG gives no picture and does not throw`() {
        val bad = listOf(
            "", "<svg", "<svg viewBox='0 0 -1 x'><path d='M0 0 L", "<html/>", "\u0000\u0001<svg>",
            "<!DOCTYPE svg [<!ENTITY a \"aaaa\"><!ENTITY b \"&a;&a;&a;&a;\">]><svg>&b;</svg>",
            "<svg>" + "<g>".repeat(SvgSize.MOST_ELEMENTS) + "</svg>",
            "<svg>" + " ".repeat(SvgSize.MOST_TEXT) + "</svg>",
        )
        for (text in bad) assertNull(SvgRaster.render(text, 100, 4096f, density = 1f))
        assertNull(SvgRaster.decode(File("no such file.svg"), 100, 4096f))
    }
}
