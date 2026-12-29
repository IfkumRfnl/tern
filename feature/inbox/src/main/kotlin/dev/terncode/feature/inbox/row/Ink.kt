package dev.terncode.feature.inbox.row

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import dev.terncode.design.tokens.Fonts
import kotlin.math.ceil

/**
 * One text style for lines that are drawn without a text node. The numbers are those of `dev.terncode.design.tokens.Type`
 * and the widths come out the same (linear advances, sub-pixel positions, no hinting). Not thread-safe: one per thread.
 */
internal class Ink(face: Typeface, density: Density, size: Float, line: Float, tracking: Float = 0f, features: String? = null) {
    private val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        typeface = face
        textSize = with(density) { size.sp.toPx() }
        hinting = Paint.HINTING_OFF
        letterSpacing = tracking / size
        fontFeatureSettings = features
    }
    private val metrics = paint.fontMetrics

    /** Whole pixels, as Compose rounds a line's height. */
    val height: Float = ceil(with(density) { line.sp.toPx() })

    /** Half of the extra height above the letters, half below (CSS). */
    val baseline: Float = (height - (metrics.descent - metrics.ascent)) / 2 - metrics.ascent

    fun width(text: CharSequence): Float = paint.measureText(text, 0, text.length)

    /** [text] on one line, with an ellipsis where it does not fit. */
    fun fit(text: String, room: Float): Line {
        val whole = width(text)
        if (whole <= room) return Line(text, whole)
        val cut = TextUtils.ellipsize(text, paint, room.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
        return Line(cut, width(cut))
    }

    fun line(text: String) = Line(text, width(text))

    /**
     * [text] on up to [lines] lines (one or two), broken between words as T3's `numberOfLines={2}` breaks it; the last
     * line ends in an ellipsis where the rest does not fit. The second is null when one line holds it all.
     */
    fun fit2(text: String, room: Float, lines: Int): Pair<Line, Line?> {
        val r = room.coerceAtLeast(0f)
        if (lines < 2 || width(text) <= r) return fit(text, r) to null
        val n = paint.breakText(text, true, r, null)
        if (n <= 0) return fit(text, r) to null
        val space = text.lastIndexOf(' ', n)
        val cut = if (space > 0) space else n
        val first = text.substring(0, cut).trimEnd()
        val rest = text.substring(cut).trimStart()
        return if (rest.isEmpty()) line(first) to null else line(first) to fit(rest, r)
    }

    /** Draws with the top of the line box at [y]. Returns where the text ends. */
    fun draw(scope: DrawScope, line: Line, x: Float, y: Float, color: Color): Float =
        drawOn(scope, line, x, y + baseline, color)

    /** Draws on a baseline, for text that stands on another style's line. */
    fun drawOn(scope: DrawScope, line: Line, x: Float, baseline: Float, color: Color): Float {
        if (line.text.isNotEmpty()) {
            paint.color = color.toArgb()
            scope.drawIntoCanvas { it.nativeCanvas.drawText(line.text, x, baseline, paint) }
        }
        return x + line.width
    }
}

/** A string that fits where it goes, and how wide it is. */
internal class Line(val text: String, val width: Float)

/** What CSS turns off together with letter-spacing. */
private const val SPACED = "liga 0, clig 0"
private const val TABULAR = "tnum"

/** Every style a row uses. */
internal class RowInks(res: Resources, density: Density) {
    private val regular = Fonts.ui(res, 400)
    private val medium = Fonts.ui(res, 500)

    // T3's thread row: the title in `text-base` (16/23), medium on a card and regular on a slim row; the rest in
    // `text-xs` (13/17), the status bold; a slim row's time in `font-mono text-sm` (14/19); all figures tabular.
    val title = Ink(medium, density, 16f, 23f)
    val titleSlim = Ink(regular, density, 16f, 23f)
    val meta = Ink(regular, density, 13f, 17f)
    val status = Ink(Fonts.ui(res, 700), density, 13f, 17f, features = TABULAR)
    val ago = Ink(regular, density, 13f, 17f, features = TABULAR)
    val slimTime = Ink(Fonts.code(res, 400), density, 14f, 19f, features = "liga 0, calt 0, $TABULAR")
    val pull = Ink(Fonts.code(res, 400), density, 13f, 17f, features = "liga 0, calt 0")

    /** The initials at an agent's logo: T3's tab, 9 on 12, bold. */
    val tab = Ink(Fonts.ui(res, 700), density, 9f, 12f, 0.3f, SPACED)
    val second = Ink(regular, density, 13f, 18f)
    val code = Ink(Fonts.code(res, 400), density, 12.5f, 18f, features = "liga 0, calt 0")
    val time = Ink(medium, density, 12f, 16f, 0.1f, SPACED)
    val clock = Ink(medium, density, 12f, 16f, 0.1f, "$SPACED, $TABULAR")
    val chip = Ink(medium, density, 12f, 16f)
    val diff = Ink(medium, density, 12f, 16f, features = TABULAR)
    val letter = Ink(Fonts.ui(res, 600), density, 14f, 14f, -0.2f, SPACED)

    // A thread group's heading: T3's `font-t3-medium text-sm` (14/20).
    val group = Ink(medium, density, 14f, 20f)

    // A project's mark in its 36 dp square: T3 sets two letters at 0.52 of the side, one at 0.6, in its code font.
    val monogram = Ink(Fonts.code(res, 700), density, 16f, 16f, features = SPACED)
    val monogramOne = Ink(Fonts.code(res, 700), density, 20f, 20f, features = SPACED)
    val emoji = Ink(regular, density, 26f, 30f)

    // The same in a row's 20 dp icon.
    val monogramSmall = Ink(Fonts.code(res, 700), density, 10.4f, 11f, features = SPACED)
    val monogramOneSmall = Ink(Fonts.code(res, 700), density, 12f, 12f, features = SPACED)
    val emojiSmall = Ink(regular, density, 14f, 17f)
    val swipe = Ink(medium, density, 14f, 22f)
    val swipeWord = Ink(medium, density, 11f, 14f)

    // Search results.
    val found = Ink(regular, density, 15f, 22f)
    val foundMark = Ink(medium, density, 15f, 22f)

    /** A word searched for, in the second line of a result. */
    val detailMark = Ink(Fonts.ui(res, 600), density, 13f, 18f)
    val detail = Ink(medium, density, 13f, 18f)
}
