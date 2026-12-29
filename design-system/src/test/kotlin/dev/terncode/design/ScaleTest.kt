package dev.terncode.design

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import dev.terncode.design.tokens.Motion
import dev.terncode.design.tokens.PressAlpha
import dev.terncode.design.tokens.Radius
import dev.terncode.design.tokens.Space
import dev.terncode.design.tokens.Type
import dev.terncode.design.tokens.hairline
import dev.terncode.design.tokens.tabular
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ScaleTest {
    private val tokens = Css.vars("tokens.css")

    private fun check(selector: String, style: TextStyle, weight: Int = 400) {
        val r = Css.rule("base.css", selector)
        assertEquals(Css.px(r.getValue("font-size")), style.fontSize.value, selector)
        assertEquals(Css.px(r.getValue("line-height")), style.lineHeight.value, selector)
        assertEquals(r["font-weight"]?.toInt() ?: weight, style.fontWeight?.weight, selector)
        assertEquals(r["letter-spacing"]?.let(Css::px) ?: 0f, style.letterSpacing.value, selector)
    }

    @Test fun `text styles are those of base css`() {
        check(".title-l", Type.titleL)
        check(".title-m", Type.titleM)
        check(".body-l", Type.bodyL)
        check(".body-m", Type.bodyM)
        check(".label-l", Type.labelL)
        check(".label-m", Type.labelM)
        check(".label-s", Type.labelS)
        check(".menu .mi", Type.menuItem)
    }

    /** The prototype sizes code for a font that is 108% as large (`size-adjust`); decision 002 has the native numbers. */
    @Test fun `code sizes are those of decision 002`() {
        val adjust = 1.08f
        fun size(css: Float) = Math.round(css * adjust).toFloat()
        val block = Css.rule("app.css", ".cb pre")
        assertEquals(size(Css.px(block.getValue("font-size"))), Type.codeBlock.fontSize.value)
        assertEquals(Css.px(block.getValue("line-height")), Type.codeBlock.lineHeight.value)
        val small = Css.rule("base.css", ".code-s")
        assertEquals(size(Css.px(small.getValue("font-size"))), Type.codeS.fontSize.value)
        assertEquals(Css.px(small.getValue("line-height")), Type.codeS.lineHeight.value)
        assertEquals(0.9f, Type.codeInline.value)
        assertEquals(listOf(400, 400), listOf(Type.codeBlock, Type.codeS).map { it.fontWeight?.weight })
        assertEquals("liga 0, calt 0", Type.codeBlock.fontFeatureSettings)
        assertEquals("tnum", Type.labelM.tabular().fontFeatureSettings)
    }

    @Test fun `radii, gutter and motion are those of tokens css`() {
        fun px(name: String) = Css.px(tokens.getValue(name))
        assertEquals(listOf(px("r-chip"), px("r-input"), px("r-card"), px("r-bar")), listOf(Radius.chip, Radius.input, Radius.card, Radius.bar).map { it.value })
        assertEquals(px("gutter"), Space.gutter.value)
        assertEquals(listOf(px("press"), px("fade"), px("nav")), listOf(Motion.PRESS_MS, Motion.FADE_MS, Motion.NAV_MS).map { it.toFloat() })
        assertEquals("cubic-bezier(.2,0,0,1)", tokens["ease"])
        assertEquals(0.9f, Motion.SHEET_DAMPING)
        assertEquals(400f, Motion.SHEET_STIFFNESS)
    }

    @Test fun `spacing steps`() {
        val steps: List<Dp> = with(Space) { listOf(x2, x4, x8, x12, x16, x20, x24, x32, x40) }
        assertEquals(listOf(2f, 4f, 8f, 12f, 16f, 20f, 24f, 32f, 40f), steps.map { it.value })
        assertEquals(48f, Space.touch.value)
    }

    @Test fun `press strength`() {
        assertEquals(0.075f, Css.px(Css.rule("base.css", ".tap:active:not(:has(button:active))::after,.tap.held::after").getValue("opacity")))
        assertEquals(PressAlpha.ROW, 0.075f)
        assertEquals(PressAlpha.ICON, Css.px(Css.rule("base.css", ".ib:active::after").getValue("opacity")))
    }

    @Test fun `a hairline is whole pixels, rounded down, never nothing`() {
        fun at(d: Float) = Density(d).hairline()
        assertEquals(listOf(1f, 1f, 2f, 2f, 3f, 3f), listOf(0.75f, 1.5f, 2f, 2.75f, 3f, 3.5f).map(::at))
    }
}
