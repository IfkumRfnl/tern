package dev.terncode.design

import dev.terncode.design.project.Affine
import dev.terncode.design.project.PathStep
import dev.terncode.design.project.SvgColor
import dev.terncode.design.project.SvgCss
import dev.terncode.design.project.SvgPath
import dev.terncode.design.project.SvgXml
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SvgModelTest {
    @Test
    fun `a favicon's file is read past its declarations and comments`() {
        val svg = SvgXml.parse(
            """<?xml version="1.0"?><!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "x" [ <!ENTITY a "b"> ]>
            <!-- made by hand --><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32"><style><![CDATA[.a{fill:#f00}]]></style>
            <g transform="translate(1 2)"><path class="a" d="M0 0h4v4z"/><circle cx="5" cy="5" r="2" /></g></svg>""",
        )
        assertNotNull(svg)
        assertEquals("0 0 32 32", svg!!.attrs["viewBox"])
        assertEquals(listOf("style", "g"), svg.children.map { it.name })
        assertEquals(".a{fill:#f00}", svg.children[0].text)
        assertEquals(listOf("path", "circle"), svg.children[1].children.map { it.name })
        assertEquals("project", SvgXml.parse("<svg><g><title>project")?.children?.single()?.children?.single()?.text)
        assertNull(SvgXml.parse("<html><body/></html>"))
    }

    @Test
    fun `path data is read as SVG writes it, however tight`() {
        val steps = SvgPath.parse("M1.5.5-1-2l2 0zm10 10H3V1C1 2 3 4 5 6s7 8 9 10Q1 1 2 2t3 3")
        assertEquals(PathStep.Move(1.5f, 0.5f), steps[0])
        // Pairs after a move are lines.
        assertEquals(PathStep.Line(-1f, -2f), steps[1])
        assertEquals(PathStep.Line(1f, -2f), steps[2])
        assertEquals(PathStep.Close, steps[3])
        // A relative move after a close starts where the subpath began.
        assertEquals(PathStep.Move(11.5f, 10.5f), steps[4])
        assertEquals(PathStep.Line(3f, 10.5f), steps[5])
        assertEquals(PathStep.Line(3f, 1f), steps[6])
        // S mirrors the last control point.
        assertEquals(PathStep.Cubic(7f, 8f, 12f, 14f, 14f, 16f), steps[8])
        assertEquals(PathStep.Quad(3f, 3f, 5f, 5f), steps[10])
    }

    @Test
    fun `an arc becomes curves that end where it ends`() {
        val steps = SvgPath.parse("M0 0a5 5 0 1 1 10 0a5 5 0 011-1")
        val cubics = steps.filterIsInstance<PathStep.Cubic>()
        assertTrue(cubics.size >= 2)
        val firstEnd = cubics.first { (it.x - 10f) * (it.x - 10f) + it.y * it.y < 1e-3f }
        assertNotNull(firstEnd)
        val last = steps.last() as PathStep.Cubic
        assertEquals(11f, last.x, 1e-3f)
        assertEquals(-1f, last.y, 1e-3f)
    }

    @Test
    fun `what cannot be read stops the path, and what came before stays`() {
        assertEquals(2, SvgPath.parse("M0 0L5 5L x").size)
        assertTrue(SvgPath.parse("garbage").isEmpty())
    }

    @Test
    fun `colours in every way a favicon writes them`() {
        assertEquals(0xFFFF0000, SvgColor.parse("#f00"))
        assertEquals(0xFF646CFF, SvgColor.parse("#646cff"))
        assertEquals(0x80112233, SvgColor.parse("#11223380"))
        assertEquals(0xFF0A141E, SvgColor.parse("rgb(10, 20, 30)"))
        assertEquals(0xFFFFFFFF, SvgColor.parse("White"))
        assertNull(SvgColor.parse("none"))
        assertEquals(0xFF000000, SvgColor.parse("currentColor"))
    }

    @Test
    fun `transforms compose left to right as SVG writes them`() {
        val m = Affine.parse("translate(10 20) scale(2)")
        assertEquals(Affine(2f, 0f, 0f, 2f, 10f, 20f), m)
        val r = Affine.parse("rotate(90 5 5)")
        // (10, 5) turns about (5, 5) to (5, 10).
        assertEquals(5f, r.a * 10 + r.c * 5 + r.e, 1e-4f)
        assertEquals(10f, r.b * 10 + r.d * 5 + r.f, 1e-4f)
    }

    @Test
    fun `style rules of the simple kind, media queries left out`() {
        val rules = SvgCss.parse("/* x */ .a, #b { fill: red; stroke:blue !important } @media (prefers-color-scheme: dark) { .a { fill: white } } path{opacity:.5}")
        assertEquals(listOf(".a", "#b", "path"), rules.map { it.first })
        assertEquals("blue", rules[0].second["stroke"])
    }
}
