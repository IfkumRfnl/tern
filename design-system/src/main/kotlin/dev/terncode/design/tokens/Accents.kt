package dev.terncode.design.tokens

import androidx.compose.ui.graphics.Color

private fun accent(base: Long, subtle: Long, fill: Long, text: Long) = Accent(Color(base), Color(subtle), Color(fill), Color(0xFFFFFFFF), Color(text))

/** The accents to choose from. Each has its own for both themes: text on every ground it stands on has the contrast that AccentsTest asks for. */
enum class AccentChoice(private val inDark: Accent?, private val inLight: Accent?) {
    Blue(null, null),
    Teal(accent(0xFF22B8A6, 0x2922B8A6, 0xFF0F766B, 0xFF4FD1C0), accent(0xFF0F766E, 0x1A0F766E, 0xFF0F766E, 0xFF0B625B)),
    Green(accent(0xFF3FB950, 0x293FB950, 0xFF23793A, 0xFF62CF78), accent(0xFF1A7F37, 0x1A1A7F37, 0xFF1A7F37, 0xFF116329)),
    Violet(accent(0xFF9B7BFF, 0x299B7BFF, 0xFF7350E0, 0xFFB8A2FF), accent(0xFF6B46D6, 0x1A6B46D6, 0xFF6B46D6, 0xFF5A36C0)),
    Rose(accent(0xFFF0618F, 0x29F0618F, 0xFFC2386B, 0xFFFF8FB3), accent(0xFFC02A63, 0x1AC02A63, 0xFFC02A63, 0xFFA61E53)),
    Orange(accent(0xFFE8833A, 0x29E8833A, 0xFFB4540F, 0xFFF5A66B), accent(0xFFB4540F, 0x1AB4540F, 0xFFB4540F, 0xFF96430A)),
    Grey(accent(0xFF9A9AA5, 0x299A9AA5, 0xFF5C5C68, 0xFFC3C3CC), accent(0xFF55555F, 0x1A55555F, 0xFF55555F, 0xFF3F3F48)),

    /** Of the wallpaper: [PhoneAccent]. */
    Phone(null, null),
    ;

    private val ownDark: Theme by lazy { inDark?.let { DarkTheme.with(it) } ?: DarkTheme }
    private val ownLight: Theme by lazy { inLight?.let { LightTheme.with(it) } ?: LightTheme }
    val dark: Theme get() = if (this == Phone) PhoneAccent.dark else ownDark
    val light: Theme get() = if (this == Phone) PhoneAccent.light else ownLight
}
