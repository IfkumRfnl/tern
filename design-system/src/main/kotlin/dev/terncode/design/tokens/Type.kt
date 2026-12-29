package dev.terncode.design.tokens

import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** Type tokens (NOTES.md, base.css; code sizes from docs/decisions/002). Styles carry no colour. */
object Type {
    /** CSS puts half of the extra line height above and half below, also on the first and last line. */
    private val lines = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None)

    @Suppress("DEPRECATION")
    private val platform = PlatformTextStyle(includeFontPadding = false)

    const val CODE_FEATURES = "liga 0, calt 0"

    /** Only where digits tick or align (NOTES.md 10). */
    const val TABULAR = "tnum"

    val titleL = ui(22f, 28f, 600, -0.3f)
    val titleM = ui(17f, 22f, 600, -0.2f)
    val bodyL = ui(16f, 24f, 400)
    val bodyM = ui(15f, 22f, 400)
    val labelL = ui(14f, 20f, 500)
    val labelM = ui(13f, 18f, 500)
    val labelS = ui(12f, 16f, 500, 0.1f)
    val codeBlock = code(14f, 19f)
    val codeS = code(13f, 17f)

    /** Inline code, relative to the text around it. */
    val codeInline = 0.9.em

    /** `.menu .mi` */
    val menuItem = ui(15f, 20f, 400)

    /**
     * Glyph advances are not rounded to whole pixels (that is what [TextMotion.Animated] means here; nothing moves). With
     * the default, lines came out 1 to 2.4% narrower than in the prototype. Text drawn with a Paint needs
     * `isLinearText` and `isSubpixelText` to get the same widths.
     */
    fun ui(size: Float, line: Float, weight: Int, tracking: Float = 0f) = TextStyle(
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = FontWeight(weight),
        letterSpacing = tracking.sp,
        fontFamily = Fonts.ui,
        // As CSS: letter-spacing turns ligatures off ("tt" in Settings).
        fontFeatureSettings = if (tracking != 0f) "liga 0, clig 0" else null,
        lineHeightStyle = lines,
        platformStyle = platform,
        textMotion = TextMotion.Animated,
    )

    /** Whole-pixel cells, so box drawing joins without seams. */
    fun code(size: Float, line: Float, weight: Int = 400) = TextStyle(
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = FontWeight(weight),
        fontFamily = Fonts.code,
        fontFeatureSettings = CODE_FEATURES,
        lineHeightStyle = lines,
        platformStyle = platform,
    )
}

/** The same style with figures of equal width. Keep the result in a field, not in a composable. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = listOfNotNull(fontFeatureSettings, Type.TABULAR).joinToString())
