package dev.terncode.feature.thread.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.text.style.ReplacementSpan
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.PathParser
import dev.terncode.design.icons.IconShape
import kotlin.math.max
import kotlin.math.min

/**
 * How a chip in a sentence looks, made once for a look: T3's accent for its kind (`composerChipPresentation.ts`),
 * made readable on the thread's ground as `contextChipAccent` does, with its icon. No ground of its own, as in T3: a table
 * or a list of files would be all boxes.
 */
internal class ChipLook(accent: Color, ground: Color, density: Float, val shape: IconShape) {
    val ink: Int = readable(accent, ground).toArgb()
    val padX = 1.5f * density
    val gap = 3.5f * density

    /** Any thread, one at a time, as the text that holds it. */
    val icon: Path by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { PathParser().parsePathString(shape.data).toPath().asAndroidPath() }

    companion object {
        val MENTION = Color(0xFF0096AF)
        val THREAD = Color(0xFF009C96)
        private const val CONTRAST = 5f

        /** The accent moved toward the text's side until it stands out from [ground] by [CONTRAST]. */
        private fun readable(accent: Color, ground: Color): Color {
            val toward = if (ground.luminance() < 0.5f) Color.White else Color.Black
            var c = accent
            var step = 0
            while (contrast(c, ground) < CONTRAST && step < 20) {
                step++
                c = mix(accent, toward, step / 20f)
            }
            return c
        }

        private fun contrast(a: Color, b: Color): Float {
            val x = a.luminance() + 0.05f
            val y = b.luminance() + 0.05f
            return max(x, y) / min(x, y)
        }

        private fun mix(a: Color, b: Color, t: Float) = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)
    }
}

/** Words that name something, with its icon: a file, a thread, a source. They do not break. */
internal class ChipSpan(private val look: ChipLook) : ReplacementSpan() {
    private val shape = look.shape

    private fun iconSize(p: Paint) = p.textSize * 0.875f

    override fun getSize(p: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        (look.padX * 2 + iconSize(p) + look.gap + p.measureText(text, start, end)).toInt() + 1

    override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
        val color = p.color
        val style = p.style
        val stroke = p.strokeWidth
        val cap = p.strokeCap
        val join = p.strokeJoin
        val middle = y + (p.ascent() + p.descent()) / 2f
        val size = iconSize(p)
        val k = size / 24f
        c.save()
        c.translate(x + look.padX, middle - size / 2f)
        c.scale(k, k)
        p.color = look.ink
        p.style = Paint.Style.STROKE
        p.strokeWidth = if (shape.stroke > 0f) shape.stroke else 2.1f
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        c.drawPath(look.icon, p)
        c.restore()

        p.style = Paint.Style.FILL
        p.strokeWidth = stroke
        c.drawText(text, start, end, x + look.padX + size + look.gap, y.toFloat(), p)
        p.color = color
        p.style = style
        p.strokeCap = cap
        p.strokeJoin = join
    }
}

/** The forges whose links T3 marks (`markdownLinkIcon`): GitHub, its mark from Octicons (MIT) on a 16 grid. */
internal object Forges {
    const val GITHUB_MARK =
        "M8 0c4.42 0 8 3.58 8 8a8.01 8.01 0 0 1-5.45 7.59c-.4.08-.55-.17-.55-.38 0-.27.01-1.13.01-2.2 0-.75-.25-1.23-.54-1.48 " +
            "1.78-.2 3.65-.88 3.65-3.95 0-.88-.31-1.59-.82-2.15.08-.2.36-1.02-.08-2.12 0 0-.67-.22-2.2.82-.64-.18-1.32-.27-2-.27s-1.36" +
            ".09-2 .27c-1.53-1.03-2.2-.82-2.2-.82-.44 1.1-.16 1.92-.08 2.12-.51.56-.82 1.28-.82 2.15 0 3.06 1.86 3.75 3.64 3.95-.23.2-.44" +
            ".55-.51 1.07-.46.21-1.61.55-2.33-.66-.15-.24-.6-.83-1.23-.82-.67.01-.27.38.01.53.34.19.73.9.82 1.13.16.45.68 1.31 2.69.94 0 " +
            ".67.01 1.3.01 1.49 0 .21-.15.45-.55.38A7.995 7.995 0 0 1 0 8c0-4.42 3.58-8 8-8Z"

    val GITHUB: Path by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { PathParser().parsePathString(GITHUB_MARK).toPath().asAndroidPath() }

    /** The mark for a web link's host, or null. */
    fun markOf(href: String): String? {
        val m = HOST.find(href) ?: return null
        val host = m.groupValues[1].lowercase()
        return if (host == "github.com" || host.endsWith(".github.com")) GITHUB_MARK else null
    }

    private val HOST = Regex("^https?://(?:[^@/?#]*@)?([^/:?#]+)", RegexOption.IGNORE_CASE)
}

/** A forge's mark before its link, filled in [color]; it stands where one character is. */
internal class MarkSpan(private val color: Int, private val mark: Path) : ReplacementSpan() {
    private fun size(p: Paint) = p.textSize * 0.875f

    override fun getSize(p: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int = (size(p) + p.textSize * 0.25f).toInt() + 1

    override fun draw(c: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, p: Paint) {
        val was = p.color
        val style = p.style
        val size = size(p)
        val middle = y + (p.ascent() + p.descent()) / 2f
        c.save()
        c.translate(x, middle - size / 2f)
        c.scale(size / 16f, size / 16f)
        p.color = color
        p.style = Paint.Style.FILL
        c.drawPath(mark, p)
        c.restore()
        p.color = was
        p.style = style
    }
}
