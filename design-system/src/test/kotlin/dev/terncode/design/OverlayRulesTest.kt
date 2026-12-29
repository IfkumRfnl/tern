package dev.terncode.design

import androidx.compose.ui.geometry.Rect
import dev.terncode.design.overlay.MenuAlign
import dev.terncode.design.overlay.MenuFrame
import dev.terncode.design.overlay.MenuPlace
import dev.terncode.design.overlay.SheetRules
import dev.terncode.design.overlay.SheetRules.Goal
import dev.terncode.design.overlay.SpringMotion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class SpringTest {
    /** Integrates x'' = -400 (x - to) - 36 x' (damping ratio 0.9 at stiffness 400) in small steps: no shared formula. */
    private fun integrate(from: Float, to: Float, v0: Float, seconds: Float): Pair<Double, Double> {
        var x = from.toDouble()
        var v = v0.toDouble()
        val h = 1e-6
        repeat((seconds / h).toInt()) {
            v += (-400 * (x - to) - 36 * v) * h
            x += v * h
        }
        return x to v
    }

    @Test fun `it is the spring of the tokens`() {
        for (t in listOf(0.00833f, 0.05f, 0.1f, 0.2f, 0.35f)) {
            for (v0 in listOf(0f, 3000f, -5000f)) {
                val s = SpringMotion(1200f, 0f, v0)
                val (x, v) = integrate(1200f, 0f, v0, t)
                assertEquals(x, s.position(t).toDouble(), 0.5, "x at $t, v0 $v0")
                assertEquals(v, s.velocity(t).toDouble(), 12.0, "v at $t, v0 $v0")
            }
        }
    }

    @Test fun `taking over keeps position and speed`() {
        val a = SpringMotion(1200f, 0f, 0f)
        val b = SpringMotion(a.position(0.08f), 600f, a.velocity(0.08f))
        assertEquals(a.position(0.08f), b.position(0f), 0.01f)
        assertEquals(a.velocity(0.08f), b.velocity(0f), 0.5f)
    }

    @Test fun `settled means it stays there`() {
        val s = SpringMotion(1200f, 0f, -8000f)
        val end = (1..2000).first { s.settled(it / 1000f) } / 1000f
        assertFalse(s.settled(end - 0.002f))
        for (i in 0..400) assertTrue(abs(s.position(end + i / 1000f)) < 0.5f)
        assertTrue(end < 0.8f, "settles in $end s")
    }

    @Test fun `the sheet is on its way in the first frame`() {
        val s = SpringMotion(1240f, 0f, 0f)
        assertTrue(1240f - s.position(0.008333f) > 10f)
    }
}

class SheetRulesTest {
    private fun goal(y: Float, v: Float, half: Float = 0f, full: Boolean = false, atFull: Boolean = false) =
        SheetRules.goal(y, v, 1000f, half, full, atFull, 66f)

    @Test fun `one rest closes past 42 percent, with the throw counted`() {
        assertEquals(Goal.Half, goal(419f, 0f))
        assertEquals(Goal.Close, goal(420f, 0f))
        assertEquals(Goal.Close, goal(100f, 2001f))
        assertEquals(Goal.Half, goal(700f, -1800f))
    }

    @Test fun `two rests go to the nearer one`() {
        assertEquals(Goal.Full, goal(199f, 0f, half = 400f, full = true))
        assertEquals(Goal.Half, goal(201f, 0f, half = 400f, full = true))
        assertEquals(Goal.Half, goal(650f, 0f, half = 400f, full = true))
        assertEquals(Goal.Close, goal(652f, 0f, half = 400f, full = true))
        // A throw up from right at the half rest needs a real movement first, unless it was full already.
        assertEquals(Goal.Half, goal(390f, -5000f, half = 400f, full = true))
        assertEquals(Goal.Full, goal(390f, -5000f, half = 400f, full = true, atFull = true))
    }

    @Test fun `scrim and resistance`() {
        assertEquals(listOf(1f, 1f, 0.5f, 0f, 0f), listOf(0f, 400f, 700f, 1000f, 1100f).map { SheetRules.dim(it, 1000f, 400f) })
        assertEquals(1f, SheetRules.dim(-30f, 1000f, 0f))
        assertEquals(0f, SheetRules.dim(0f, 0f, 0f))
        assertEquals(listOf(-18f, 0f, 50f), listOf(-100f, 0f, 50f).map(SheetRules::resisted))
    }
}

class MenuFrameTest {
    private val frame = MenuFrame(1080f, 2400f, 2.75f)
    private fun spot(a: Rect, place: MenuPlace = MenuPlace(), w: Float = 572f, h: Float = 600f) = frame.spot(a, w, h, place)

    @Test fun `below the anchor, above when there is no room or when asked`() {
        val middle = Rect(100f, 1000f, 300f, 1132f)
        assertEquals(1132f + 22f, spot(middle).top)
        assertEquals(1000f - 600f - 22f, spot(middle, MenuPlace(up = true)).top)
        assertTrue(spot(Rect(100f, 2200f, 300f, 2332f)).up)
        assertFalse(spot(Rect(100f, 100f, 300f, 232f), MenuPlace(up = true)).up)
    }

    @Test fun `aligned, and 12 dp inside the edges`() {
        val a = Rect(700f, 1000f, 1060f, 1132f)
        assertEquals(1080f - 572f - 33f, spot(a).left)
        assertEquals(1060f - 572f, spot(a, MenuPlace(MenuAlign.End)).left, 13.1f)
        assertEquals(400f - 286f, spot(Rect(300f, 0f, 500f, 132f), MenuPlace(MenuAlign.Center)).left)
        assertEquals(33f, spot(Rect(0f, 1000f, 100f, 1132f), MenuPlace(MenuAlign.End)).left)
    }

    @Test fun `a menu as high as the screen stays on it`() {
        val s = spot(Rect(0f, 1200f, 100f, 1332f), h = 2334f)
        assertEquals(33f, s.top)
    }

    @Test fun `a long menu from the bottom bar stays above it and below the status bar`() {
        val barred = MenuFrame(1080f, 2400f, 2.75f, top = 110f, bottom = 60f)
        val funnel = Rect(900f, 2180f, 1032f, 2312f)
        val up = MenuPlace(MenuAlign.End, up = true)
        val tallest = barred.tallest(funnel, up)
        assertEquals(2180f - 22f - 110f - 33f, tallest)
        val s = barred.spot(funnel, 572f, tallest, up)
        assertTrue(s.up)
        assertEquals(110f + 33f, s.top)
        assertTrue(s.top + tallest <= funnel.top)
        assertEquals(110f + 33f, barred.spot(Rect(0f, 1200f, 100f, 1332f), 572f, 2400f - 170f - 66f, MenuPlace()).top)
    }
}
