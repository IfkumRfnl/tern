package dev.terncode.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.terncode.design.tokens.DarkTheme
import dev.terncode.design.tokens.LightTheme
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.ThemeMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ThemeTest {
    private fun colors(t: Theme): Map<String, Color> = surfaces(t) + status(t) + code(t) + marks(t)

    private fun surfaces(t: Theme) = mapOf(
        "bg-base" to t.bg.base, "bg-raised" to t.bg.raised, "bg-overlay" to t.bg.overlay, "bg-inset" to t.bg.inset,
        "bg-track" to t.bg.track, "bg-thumb" to t.bg.thumb, "scrim" to t.bg.scrim, "state" to t.bg.state,
        "stroke-subtle" to t.stroke.subtle, "stroke-strong" to t.stroke.strong,
        "text-primary" to t.text.primary, "text-secondary" to t.text.secondary, "text-tertiary" to t.text.tertiary,
        "accent" to t.accent.base, "accent-subtle" to t.accent.subtle, "accent-fill" to t.accent.fill,
        "on-accent" to t.accent.onFill, "accent-text" to t.accent.text,
    )

    private fun status(t: Theme) = mapOf(
        "success" to t.status.success, "warning" to t.status.warning, "warning-fill" to t.status.warningFill,
        "danger" to t.status.danger, "danger-text" to t.status.dangerText, "merged" to t.status.merged,
        "success-subtle" to t.status.subtle.success, "warning-subtle" to t.status.subtle.warning,
        "danger-subtle" to t.status.subtle.danger,
    )

    private fun code(t: Theme) = mapOf(
        "syn-key" to t.code.syntax.keyword, "syn-str" to t.code.syntax.string, "syn-num" to t.code.syntax.number,
        "syn-fn" to t.code.syntax.function, "syn-com" to t.code.syntax.comment,
        "add-bg" to t.code.diff.addBg, "add-word" to t.code.diff.addWord, "add-text" to t.code.diff.addText,
        "del-bg" to t.code.diff.delBg, "del-word" to t.code.diff.delWord, "del-text" to t.code.diff.delText,
    )

    private fun marks(t: Theme) = mapOf(
        "chart-1" to t.marks.chart.first, "chart-2" to t.marks.chart.second, "chart-3" to t.marks.chart.third,
        "env-studio" to t.marks.env.studio, "env-laptop" to t.marks.env.laptop,
        "env-cloud" to t.marks.env.cloud, "env-mini" to t.marks.env.mini,
    ) + (0 until 6).flatMap { i ->
        listOf("av${i + 1}" to t.marks.avatar[i].fill, "av${i + 1}t" to t.marks.avatar[i].letter)
    }

    /** Both directions: no token with a wrong value, and no colour in the style sheet without a token. */
    private fun check(sheet: String, theme: Theme) {
        val wanted = Css.vars(sheet).filterValues { it.startsWith("#") || it.startsWith("rgba") }
            .mapValues { "%08X".format(Css.color(it.value)) }
        val have = colors(theme).mapValues { "%08X".format(it.value.toArgb()) }
        assertEquals(wanted.toSortedMap(), have.toSortedMap())
    }

    @Test fun `dark colours are those of tokens css`() = check("tokens.css", DarkTheme)

    @Test fun `light colours are those of light css`() = check("light.css", LightTheme)

    @Test fun `the theme follows the system unless overridden`() {
        assertSame(DarkTheme, ThemeMode.System.resolve(true))
        assertSame(LightTheme, ThemeMode.System.resolve(false))
        assertSame(DarkTheme, ThemeMode.Dark.resolve(false))
        assertSame(LightTheme, ThemeMode.Light.resolve(true))
        assertEquals(listOf(true, false), listOf(DarkTheme.dark, LightTheme.dark))
    }

    /** NOTES.md: text at least 4.5 to 1 on every surface it may stand on. */
    @Test fun `text has contrast`() {
        for (t in listOf(DarkTheme, LightTheme)) {
            for (bg in listOf(t.bg.base, t.bg.raised, t.bg.overlay)) {
                for (c in listOf(t.text.primary, t.text.secondary, t.text.tertiary, t.accent.text, t.status.dangerText)) {
                    val r = contrast(c, bg)
                    assertTrue(r >= 4.5, "$c on $bg is $r")
                }
            }
            assertTrue(contrast(t.accent.onFill, t.accent.fill) >= 4.5)
        }
    }

    private fun contrast(a: Color, b: Color): Double {
        val (x, y) = listOf(luminance(a), luminance(b)).sorted()
        return (y + 0.05) / (x + 0.05)
    }

    private fun luminance(c: Color): Double {
        fun f(v: Float) = if (v <= 0.04045f) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        return 0.2126 * f(c.red) + 0.7152 * f(c.green) + 0.0722 * f(c.blue)
    }
}
