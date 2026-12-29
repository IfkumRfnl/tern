package dev.terncode.feature.thread.text

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.terncode.design.tokens.Fonts
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.ThreadChoices
import dev.terncode.feature.thread.model.Alert
import dev.terncode.markdown.LevelKind
import dev.terncode.markdown.highlight.Inks
import dev.terncode.markdown.highlight.Token
import kotlin.math.ceil
import kotlin.math.roundToInt

/** What a block is drawn with. A block made for another one is made again. */
internal class Look(val theme: Theme, val density: Density, val width: Int, res: Resources) {
    private val faces = Faces(res)
    private val text = theme.text
    private val codeScale = ThreadChoices.codeScale

    val height = res.displayMetrics.heightPixels
    val gutter = px(16f)
    val room = width - 2 * gutter

    /** The padding and the edge of `.um`. */
    val cardX = px(16f)
    val cardY = px(12f)

    /** The user's card stands at the right, as T3's bubble: at most this wide, from [bubbleLeft] when it is that wide. */
    val bubble = room * 85 / 100
    val bubbleLeft = width - gutter - bubble

    /** What a level of a list or a quote takes from the line; it grows with the text, whose marker stands in it. */
    private val bullet = spaced(18f)
    private val ordered = spaced(28f)
    private val task = spaced(26f)
    private val quote = px(14f)

    fun indentOf(kind: LevelKind): Int = when (kind) {
        LevelKind.QUOTE -> quote
        LevelKind.BULLET -> bullet
        LevelKind.ORDERED -> ordered
        LevelKind.TASK_OPEN, LevelKind.TASK_DONE -> task
    }

    val body = ink(faces.regular, 16f, 24f, text.primary)

    /** T3 `markdownTheme.ts`: h1 21, h2 19, h3 17, the others 15, on lines of 1.35. */
    private val headings = arrayOf(21f to 28f, 19f to 26f, 17f to 24f, 15f to 22f).map { (size, line) -> ink(faces.semibold, size, line, text.primary, -0.2f) }

    fun heading(level: Int): Ink = headings[(level - 1).coerceIn(0, 3)]
    val html = ink(faces.regular, 16f, 24f, text.secondary)
    val cell = ink(faces.regular, 14f, 20f, text.primary, features = Type.TABULAR)
    val cellHead = ink(faces.semibold, 14f, 20f, text.primary)
    val label = ink(faces.medium, 13f, 18f, text.secondary)
    val labelBad = ink(faces.medium, 13f, 18f, theme.status.dangerText)
    val labelQuiet = ink(faces.medium, 13f, 18f, text.tertiary)
    val step = ink(faces.regular, 13f, 18f, text.secondary)
    val stepOpen = ink(faces.regular, 13f, 18f, text.primary)
    val stepCode = code(13f, 18f, text.secondary)
    val stepCodeOpen = code(13f, 18f, text.primary)
    val stepEnd = ink(faces.medium, 12f, 16f, text.tertiary, 0.1f)
    val stepBad = ink(faces.medium, 12f, 16f, theme.status.dangerText, 0.1f)
    val added = ink(faces.medium, 12f, 16f, theme.status.success, features = Type.TABULAR)
    val removed = ink(faces.medium, 12f, 16f, theme.status.dangerText, features = Type.TABULAR)
    val caption = ink(faces.medium, 12f, 16f, text.tertiary)
    val captionBad = ink(faces.medium, 12f, 16f, theme.status.dangerText)

    /** What a provider said about an error. */
    val detail = ink(faces.regular, 14f, 20f, text.primary)
    val captionPath = code(13f, 17f, text.secondary)
    val more = ink(faces.medium, 14f, 20f, text.secondary, features = Type.TABULAR)
    val output = code(13f, 17f, text.secondary)
    /** T3 EnrichedMarkdownText codeBlock: 0.9 of the body's 16, on the body's line of 23. */
    val codeText = code(14.4f * codeScale, 23f * codeScale, text.primary)
    val viewer = code(14f * codeScale, 20f * codeScale, text.primary)
    val diffText = code(13f * codeScale, 19f * codeScale, text.primary)
    val lineNumber = code(12f * codeScale, 19f * codeScale, text.tertiary)

    val spans = Spans(faces, theme, density.density)

    /** One set per thread that draws code: a run may be recorded while the main thread draws another. */
    val pens: ThreadLocal<Pens> = ThreadLocal.withInitial { Pens(this) }

    fun colorOf(alert: Alert): Color = when (alert) {
        Alert.Note -> theme.accent.text
        Alert.Tip -> theme.status.success
        Alert.Important -> theme.status.merged
        Alert.Warning -> theme.status.warning
        Alert.Caution -> theme.status.dangerText
    }

    fun alert(alert: Alert): Ink = alerts[alert.ordinal]

    private val alerts = Alert.entries.map { ink(faces.semibold, 16f, 24f, colorOf(it)) }

    private fun spaced(dp: Float): Int = px(dp * density.fontScale.coerceIn(1f, 1.5f))

    fun px(dp: Float): Int = with(density) { dp.dp.toPx() }.roundToInt()

    fun isFor(theme: Theme, density: Density, width: Int) =
        this.theme === theme && this.width == width && this.density.density == density.density && this.density.fontScale == density.fontScale && codeScale == ThreadChoices.codeScale

    private fun ink(face: Typeface, size: Float, line: Float, color: Color, tracking: Float = 0f, features: String? = null): Ink {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
        paint.typeface = face
        paint.textSize = with(density) { size.sp.toPx() }
        paint.hinting = Paint.HINTING_OFF
        paint.letterSpacing = tracking / size
        paint.color = color.toArgb()
        // As CSS: letter-spacing turns ligatures off.
        paint.fontFeatureSettings = listOfNotNull("liga 0, clig 0".takeIf { tracking != 0f }, features).joinToString().ifEmpty { null }
        return Ink(paint, with(density) { line.sp.toPx() })
    }

    /** Whole-pixel cells, so box drawing joins without seams. */
    private fun code(size: Float, line: Float, color: Color): Ink {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.typeface = faces.code
        paint.textSize = with(density) { size.sp.toPx() }
        paint.color = color.toArgb()
        paint.fontFeatureSettings = Type.CODE_FEATURES
        return Ink(paint, with(density) { line.sp.toPx() })
    }
}

internal class Faces(res: Resources) {
    val regular = Fonts.ui(res, 400)
    val medium = Fonts.ui(res, 500)
    val semibold = Fonts.ui(res, 600)
    val code = Fonts.code(res, 400)
    val codeBold = Fonts.code(res, 600)
}

/** A style of text: its paint, which nobody changes, and the box of its line. */
internal class Ink(val paint: TextPaint, line: Float) {
    /** Whole pixels, as Compose rounds a line's height. */
    val line = ceil(line).toInt()

    /** Half of the extra height above the letters, half below (CSS). */
    val baseline: Int

    init {
        val m = paint.fontMetrics
        baseline = ((this.line - (m.descent - m.ascent)) / 2 - m.ascent).roundToInt()
    }

    /** Width of one column of a code font. */
    val advance: Float by lazy(LazyThreadSafetyMode.PUBLICATION) { paint.measureText("0") }

    fun width(text: String): Float = paint.measureText(text)
}

/** The colours of code runs, as paints of one thread. */
internal class Pens(look: Look) {
    private val file = inks(look) { Inks.of(it, look.theme.dark) }
    private val chat = inks(look) { Inks.chat(it, look.theme.dark) }

    fun of(piece: CodePiece): Array<Paint> = if (piece.chat) chat else file

    /** The official client's colours for code; what has none is in the text's colour. */
    private fun inks(look: Look, of: (Int) -> Int): Array<Paint> =
        Array(Token.COUNT) { kind -> Paint(look.codeText.paint).also { it.color = of(kind).let { c -> if (c == 0) look.theme.text.primary.toArgb() else c } } }

    val diff = Paint(look.diffText.paint)
    val number = Paint(look.lineNumber.paint)
    val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var chars = CharArray(256)
        private set

    fun chars(size: Int): CharArray {
        if (chars.size < size) chars = CharArray(size * 2)
        return chars
    }
}
