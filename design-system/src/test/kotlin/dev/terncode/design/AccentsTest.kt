package dev.terncode.design

import android.R.color as Of
import androidx.compose.ui.graphics.Color
import dev.terncode.design.tokens.AccentChoice
import dev.terncode.design.tokens.PhoneAccent
import kotlin.math.pow
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AccentsTest {
    private fun light(c: Color): Double {
        fun part(v: Float) = if (v <= 0.04045f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * part(c.red) + 0.7152 * part(c.green) + 0.0722 * part(c.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val (high, low) = listOf(light(a), light(b)).sortedDescending()
        return (high + 0.05) / (low + 0.05)
    }

    @Test
    fun `every accent can be read in both themes`() {
        for (a in AccentChoice.entries) for (t in listOf(a.dark, a.light)) {
            val name = "$a ${if (t.dark) "dark" else "light"}"
            for (ground in listOf(t.bg.base, t.bg.raised, t.bg.overlay, t.bg.inset)) {
                assertTrue(contrast(t.accent.text, ground) >= 4.5, "$name text: ${contrast(t.accent.text, ground)}")
                assertTrue(contrast(t.accent.base, ground) >= 3.0, "$name base: ${contrast(t.accent.base, ground)}")
            }
            assertTrue(contrast(t.accent.onFill, t.accent.fill) >= 4.5, "$name on its fill: ${contrast(t.accent.onFill, t.accent.fill)}")
        }
    }

    /** A grey of a tone is as light as any colour of that tone, so what holds for greys holds for every wallpaper. */
    private fun grey(tone: Int): Color {
        val y = if (tone > 8) ((tone + 16) / 116.0).pow(3.0) else tone / 903.3
        val v = (if (y <= 0.0031308) y * 12.92 else 1.055 * y.pow(1 / 2.4) - 0.055).toFloat().coerceIn(0f, 1f)
        return Color(v, v, v)
    }

    @Test
    fun `words can be read on every ground made of the phone's colours`() {
        fun colour(id: Int) = grey(TONES.getValue(id))
        for ((source, pair) in listOf("tones" to PhoneAccent.fromTones(::colour), "roles" to PhoneAccent.fromRoles(::colour))) with(pair) {
            for (t in listOf(dark, light)) {
                val name = "$source ${if (t.dark) "dark" else "light"}"
                for ((what, ground) in mapOf("base" to t.bg.base, "raised" to t.bg.raised, "overlay" to t.bg.overlay, "inset" to t.bg.inset, "mine" to t.bg.mine)) {
                    for (c in listOf(t.text.primary, t.text.secondary, t.text.tertiary, t.accent.text)) assertTrue(contrast(c, ground) >= 4.5, "$name on $what: ${contrast(c, ground)}")
                }
                assertTrue(contrast(t.accent.onFill, t.accent.fill) >= 4.5, name)
            }
        }
    }

    private companion object {
        val TONES = mapOf(
            Of.system_accent1_100 to 90, Of.system_accent1_200 to 80, Of.system_accent1_300 to 70, Of.system_accent1_600 to 40, Of.system_accent1_700 to 30, Of.system_accent1_800 to 20,
            Of.system_neutral1_0 to 100, Of.system_neutral1_10 to 99, Of.system_neutral1_50 to 95, Of.system_neutral1_100 to 90, Of.system_neutral1_700 to 30, Of.system_neutral1_800 to 20,
            Of.system_neutral1_900 to 10, Of.system_neutral1_1000 to 0,
            Of.system_neutral2_200 to 80, Of.system_neutral2_300 to 70, Of.system_neutral2_600 to 40, Of.system_neutral2_700 to 30,
            Of.system_surface_dark to 6, Of.system_surface_container_lowest_dark to 4, Of.system_surface_container_low_dark to 10, Of.system_surface_container_dark to 12,
            Of.system_surface_container_high_dark to 17, Of.system_surface_container_highest_dark to 22, Of.system_on_surface_dark to 90, Of.system_on_surface_variant_dark to 80,
            Of.system_outline_variant_dark to 30,
            Of.system_surface_light to 98, Of.system_surface_container_lowest_light to 100, Of.system_surface_container_low_light to 96, Of.system_surface_container_light to 94,
            Of.system_surface_container_high_light to 92, Of.system_surface_container_highest_light to 90, Of.system_on_surface_light to 10, Of.system_on_surface_variant_light to 30,
            Of.system_outline_variant_light to 80,
        )
    }
}
