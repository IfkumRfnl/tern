// Which colour of the phone goes where follows T3 Code apps/mobile/src/lib/materialYouTheme.android.ts at bd8b92385 (MIT, see
// NOTICE): surfaces, outlines and words too, not the accent alone.
package dev.terncode.design.tokens

import android.R.color as Of
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp

/**
 * The colours that Android 12 and later make of the wallpaper (Material You). The numbers of the palette are tones, so what
 * stands on what has the same contrast with every wallpaper. Colours that mean something (status, diffs, code) stay.
 */
object PhoneAccent {
    internal class Both(val seed: List<Color>, val dark: Theme, val light: Theme)

    private var both by mutableStateOf<Both?>(null)
    val isPossible: Boolean get() = both != null
    internal val dark: Theme get() = both?.dark ?: DarkTheme
    internal val light: Theme get() = both?.light ?: LightTheme

    /** Again when the app comes to the front: the wallpaper may be another, or the contrast the user set. */
    fun read(context: Context) {
        if (Build.VERSION.SDK_INT < 31) return
        fun colour(id: Int) = Color(context.getColor(id))
        val now = if (Build.VERSION.SDK_INT >= 34) fromRoles(::colour) else fromTones(::colour)
        // The same colours stay the same objects: a new theme would draw everything again.
        if (both?.seed != now.seed) both = now
    }

    @RequiresApi(31)
    internal fun fromTones(colour: (Int) -> Color) = make(colour) { tone, dark ->
        if (dark) mixedDark(tone) else mixedLight(tone)
    }

    @RequiresApi(34)
    internal fun fromRoles(colour: (Int) -> Color) = make(colour, ::named)

    @RequiresApi(31)
    private fun make(colour: (Int) -> Color, roles: ((Int) -> Color, Boolean) -> Roles): Both {
        val seed = ArrayList<Color>()
        fun tone(id: Int) = colour(id).also { seed += it }
        val fill = tone(Of.system_accent1_600)
        val soft = tone(Of.system_accent1_300)
        val dark = dark(::tone, roles(::tone, true), Accent(soft, soft.copy(alpha = 0.16f), fill, Color.White, tone(Of.system_accent1_200)))
        val light = light(::tone, roles(::tone, false), Accent(fill, fill.copy(alpha = 0.1f), fill, Color.White, tone(Of.system_accent1_700)))
        return Both(seed, dark, light)
    }

    /** Material's roles, by their names there. */
    private class Roles(
        val surface: Color, val lowest: Color, val low: Color, val container: Color, val high: Color, val highest: Color,
        val onSurface: Color, val onVariant: Color, val outlineVariant: Color,
    )

    /** From Android 14 on the phone says them itself, with the contrast that the user set. */
    @RequiresApi(34)
    private fun named(tone: (Int) -> Color, dark: Boolean): Roles = if (dark) Roles(
        tone(Of.system_surface_dark), tone(Of.system_surface_container_lowest_dark), tone(Of.system_surface_container_low_dark), tone(Of.system_surface_container_dark), tone(Of.system_surface_container_high_dark),
        tone(Of.system_surface_container_highest_dark), tone(Of.system_on_surface_dark), tone(Of.system_on_surface_variant_dark), tone(Of.system_outline_variant_dark),
    ) else Roles(
        tone(Of.system_surface_light), tone(Of.system_surface_container_lowest_light), tone(Of.system_surface_container_low_light), tone(Of.system_surface_container_light), tone(Of.system_surface_container_high_light),
        tone(Of.system_surface_container_highest_light), tone(Of.system_on_surface_light), tone(Of.system_on_surface_variant_light), tone(Of.system_outline_variant_light),
    )

    // Before that they are mixed: they lie between the tones the phone gives, at 4, 6, 10, 12, 17 and 22 in the dark, at 100, 98,
    // 96, 94, 92 and 90 in the light.

    @RequiresApi(31)
    private fun mixedDark(tone: (Int) -> Color): Roles {
        val black = tone(Of.system_neutral1_1000)
        val ten = tone(Of.system_neutral1_900)
        val twenty = tone(Of.system_neutral1_800)
        return Roles(
            lerp(black, ten, 0.6f), lerp(black, ten, 0.4f), ten, lerp(ten, twenty, 0.2f), lerp(ten, twenty, 0.7f), lerp(twenty, tone(Of.system_neutral1_700), 0.2f),
            tone(Of.system_neutral1_100), tone(Of.system_neutral2_200), tone(Of.system_neutral2_700),
        )
    }

    @RequiresApi(31)
    private fun mixedLight(tone: (Int) -> Color): Roles {
        val high = tone(Of.system_neutral1_50)
        val low = tone(Of.system_neutral1_100)
        val top = tone(Of.system_neutral1_10)
        return Roles(
            lerp(high, top, 0.75f), tone(Of.system_neutral1_0), lerp(high, top, 0.25f), lerp(low, high, 0.8f), lerp(low, high, 0.4f), low,
            tone(Of.system_neutral1_900), tone(Of.system_neutral2_700), tone(Of.system_neutral2_200),
        )
    }

    @RequiresApi(31)
    private fun dark(tone: (Int) -> Color, r: Roles, accent: Accent): Theme {
        val bg = Backgrounds(
            base = r.surface, raised = r.container, overlay = r.high, inset = r.lowest, track = r.low, thumb = tone(Of.system_neutral1_700), scrim = DarkTheme.bg.scrim, state = DarkTheme.bg.state,
            // T3's is tone 30. A little darker, so that the faint words on it can be read too.
            mine = lerp(tone(Of.system_accent1_800), tone(Of.system_accent1_700), 0.5f),
        )
        return with(DarkTheme) {
            Theme(true, bg, Strokes(r.outlineVariant.copy(alpha = 0.5f).compositeOver(r.surface), r.outlineVariant), TextColors(r.onSurface, r.onVariant, tone(Of.system_neutral2_300)), accent, status, code, marks)
        }
    }

    @RequiresApi(31)
    private fun light(tone: (Int) -> Color, r: Roles, accent: Accent): Theme {
        val bg = Backgrounds(
            base = r.surface, raised = r.container, overlay = r.high, inset = r.high, track = r.highest, thumb = r.lowest, scrim = LightTheme.bg.scrim, state = LightTheme.bg.state,
            // T3 fills it with the accent and writes in white. Here the words of a thread have one colour, so it is the accent's light tone.
            mine = tone(Of.system_accent1_100),
        )
        return with(LightTheme) {
            Theme(false, bg, Strokes(r.outlineVariant.copy(alpha = 0.65f).compositeOver(r.surface), r.outlineVariant), TextColors(r.onSurface, r.onVariant, tone(Of.system_neutral2_600)), accent, status, code, marks)
        }
    }
}
