package dev.terncode.design.tokens

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * One immutable object per theme. Components take it as a parameter (never a CompositionLocal), so a theme change
 * recomposes what uses it and a hot path reads plain fields. Names follow design/prototype/src/tokens.css.
 */
@Immutable
class Theme internal constructor(
    val dark: Boolean,
    val bg: Backgrounds,
    val stroke: Strokes,
    val text: TextColors,
    val accent: Accent,
    val status: Status,
    val code: CodeColors,
    val marks: Marks,
) {
    /** The same with another accent. */
    internal fun with(accent: Accent) = Theme(dark, bg, stroke, text, accent, status, code, marks)
}

@Immutable
class Backgrounds internal constructor(
    val base: Color,
    val raised: Color,
    val overlay: Color,
    val inset: Color,
    val track: Color,
    val thumb: Color,
    /** Behind sheets and under the back gesture. */
    val scrim: Color,
    /** The press overlay; its alpha comes from the component. */
    val state: Color,
    /** The card of what the user wrote. T3's user-bubble: with the phone's colours it is the one tinted surface of a thread. */
    val mine: Color = raised,
)

@Immutable
class Strokes internal constructor(val subtle: Color, val strong: Color)

@Immutable
class TextColors internal constructor(val primary: Color, val secondary: Color, val tertiary: Color)

@Immutable
class Accent internal constructor(
    val base: Color,
    val subtle: Color,
    val fill: Color,
    val onFill: Color,
    /** Accent-coloured text. [base] is for outlines, dots and meters. */
    val text: Color,
)

@Immutable
class Status internal constructor(
    val success: Color,
    val warning: Color,
    val warningFill: Color,
    val danger: Color,
    val dangerText: Color,
    val merged: Color,
    val subtle: StatusTints,
)

@Immutable
class StatusTints internal constructor(val success: Color, val warning: Color, val danger: Color)

@Immutable
class CodeColors internal constructor(val syntax: Syntax, val diff: DiffColors)

@Immutable
class Syntax internal constructor(
    val keyword: Color,
    val string: Color,
    val number: Color,
    val function: Color,
    val comment: Color,
)

@Immutable
class DiffColors internal constructor(
    val addBg: Color,
    val addWord: Color,
    val addText: Color,
    val delBg: Color,
    val delWord: Color,
    val delText: Color,
)

@Immutable
class Marks internal constructor(val chart: ChartColors, val avatar: AvatarSet, val env: EnvColors)

@Immutable
class ChartColors internal constructor(val first: Color, val second: Color, val third: Color)

@Immutable
class AvatarColors internal constructor(val fill: Color, val letter: Color)

@Immutable
class AvatarSet internal constructor(private vararg val all: AvatarColors) {
    val size get() = all.size

    /** Any index is valid: projects past the last pair start over. */
    operator fun get(i: Int): AvatarColors = all[i.mod(all.size)]
}

@Immutable
class EnvColors internal constructor(val studio: Color, val laptop: Color, val cloud: Color, val mini: Color)

/** What the user picked. [System] follows the phone. */
enum class ThemeMode {
    System, Dark, Light;

    fun resolve(systemDark: Boolean, accent: AccentChoice = AccentChoice.Blue): Theme = when (this) {
        Dark -> accent.dark
        Light -> accent.light
        System -> if (systemDark) accent.dark else accent.light
    }
}
