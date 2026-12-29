package dev.terncode.spike.s4

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.PrecomputedText
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import dev.terncode.R
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Pixel sizes shared by both renderers, so a Compose block and a Canvas block occupy the same space. */
internal class Dims(res: Resources) {
    private val d = res.displayMetrics
    private val density = d.density
    @Suppress("DEPRECATION") private val scaled = d.scaledDensity
    fun dp(v: Float) = (v * density).roundToInt()
    fun sp(v: Float) = v * scaled
    val width = d.widthPixels
    val gutter = dp(16f)
    val gap = dp(6f)
    val indent = dp(22f)
    val card = dp(14f)
    val codePad = dp(12f)
    val codeLine = sp(19f).roundToInt()
    val work = dp(40f)
    val radius = dp(20f).toFloat()
    val small = dp(8f).toFloat()
    val textWidth = width - 2 * gutter
}

private class FaceSpan(private val face: Typeface, private val scale: Float, private val features: String?) :
    MetricAffectingSpan() {
    override fun updateMeasureState(p: TextPaint) = apply(p)
    override fun updateDrawState(p: TextPaint) = apply(p)
    private fun apply(p: TextPaint) {
        p.typeface = face
        if (scale != 1f) p.textSize *= scale
        if (features != null) p.fontFeatureSettings = features
    }
}

/** Builds `StaticLayout` over `PrecomputedText`, so shaping and line breaking are done before the main thread draws. */
internal class LayoutFactory(
    res: Resources,
    private val p: Palette,
    val dims: Dims,
    private val codeMode: Mode,
    private val proseMode: Mode,
) {
    private val geist = face(res, R.font.geist, 400, "sans-serif")
    private val geist500 = face(res, R.font.geist, 500, "sans-serif")
    private val geist600 = face(res, R.font.geist, 600, "sans-serif")
    private val mono = face(res, R.font.iosevka_regular, 400, "monospace")

    private val body = paint(geist, 16f, p.textPrimary)
    private val h1 = paint(geist600, 22f, p.textPrimary).apply { letterSpacing = -0.3f / 22f }
    private val h2 = paint(geist600, 17f, p.textPrimary).apply { letterSpacing = -0.2f / 17f }
    private val label = paint(geist500, 13f, p.textSecondary).apply { fontFeatureSettings = "tnum" }
    private val cell = paint(geist, 13f, p.textPrimary)
    private val code = paint(mono, 14f, p.textPrimary).apply { fontFeatureSettings = CODE_FEATURES }

    /** Width of one code column. */
    val advance = code.measureText("0")

    /** One set of paints per thread that draws code runs. */
    private val pens = ThreadLocal.withInitial { pens() }

    private fun pens(): Pens {
        val byKind = Array(Span.COUNT + 1) { k ->
            Paint(code).also { if (k != RunsBox.PLAIN) it.color = color(k) ?: p.textPrimary }
        }
        // The same baseline as LineHeightSpan.Standard.
        val fm = code.fontMetricsInt
        val descent = (fm.descent * dims.codeLine.toFloat() / (fm.descent - fm.ascent)).roundToInt()
        return Pens(byKind, advance, dims.codeLine, (dims.codeLine - descent).toFloat())
    }

    private fun face(res: Resources, id: Int, weight: Int, fallback: String): Typeface {
        val font = Font.Builder(res, id).setFontVariationSettings("'wght' $weight").setWeight(weight).build()
        return Typeface.CustomFallbackBuilder(FontFamily.Builder(font).build()).setSystemFallback(fallback).build()
    }

    private fun paint(face: Typeface, sp: Float, color: Int) = TextPaint(TextPaint.ANTI_ALIAS_FLAG).also {
        it.typeface = face
        it.textSize = dims.sp(sp)
        it.color = color
    }

    private fun paint(role: Role) = when (role) {
        Role.BODY -> body
        Role.H1 -> h1
        Role.H2 -> h2
        Role.LABEL -> label
        Role.CELL -> cell
        Role.CODE -> code
    }

    private fun lineHeight(role: Role) = when (role) {
        Role.BODY -> dims.sp(24f).roundToInt()
        Role.H1 -> dims.sp(28f).roundToInt()
        Role.H2 -> dims.sp(22f).roundToInt()
        Role.LABEL, Role.CELL -> dims.sp(18f).roundToInt()
        Role.CODE -> dims.codeLine
    }

    private fun span(kind: Int): Any = when (kind) {
        Span.BOLD -> FaceSpan(geist600, 1f, null)
        Span.CODE -> FaceSpan(mono, 1.02f, CODE_FEATURES)
        else -> ForegroundColorSpan(color(kind) ?: p.delText)
    }

    private fun color(kind: Int): Int? = when (kind) {
        Span.LINK -> p.accent
        Span.KEY -> p.synKey
        Span.STR -> p.synStr
        Span.NUM -> p.synNum
        Span.FN -> p.synFn
        Span.COM -> p.synCom
        Span.ADD -> p.addText
        Span.DEL -> p.delText
        else -> null
    }

    private fun layout(r: RichText, role: Role, width: Int): StaticLayout {
        val paint = paint(role)
        val text = SpannableString(r.text)
        var i = 0
        while (i < r.spans.size) {
            text.setSpan(span(r.spans[i + 2]), r.spans[i], r.spans[i + 1], Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            i += 3
        }
        text.setSpan(LineHeightSpan.Standard(lineHeight(role)), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        val source: CharSequence = if (mode(role) == Mode.PRECOMPUTED) precomputed(text, paint) else text
        return StaticLayout.Builder.obtain(source, 0, source.length, paint, width)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(false)
            .build()
    }

    private fun mode(role: Role) = if (role == Role.CODE) codeMode else proseMode

    private fun precomputed(text: Spanned, paint: TextPaint) = PrecomputedText.create(
        text,
        PrecomputedText.Params.Builder(paint)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .build(),
    )

    /** The block's layouts, or null for blocks that have no text to lay out. */
    fun box(b: Block): TextBox? = when (b) {
        is TextBlock -> textBox(b)
        is CodeBlock -> codeBox(b)
        is TableBlock -> tableBox(b)
        is UserBlock -> single(layout(b.rich, Role.BODY, dims.textWidth - 2 * dims.card))
        is WorkBlock -> single(layout(b.rich, Role.LABEL, dims.textWidth))
        is ImageBlock -> null
    }

    private fun codeBox(b: CodeBlock): TextBox {
        val width = ceil((b.cols + 1) * advance).toInt()
        if ((codeMode == Mode.RUNS || codeMode == Mode.RECORDED) && RunsBox.fits(b.code.text)) {
            return RunsBox(b.code, b.lines, width + dims.codePad, dims.codePad, dims.codeLine, pens)
        }
        val l = layout(b.code, Role.CODE, width)
        return LayoutBox(b.lines * dims.codeLine, width + dims.codePad, arrayOf(l), intArrayOf(dims.codePad, 0))
    }

    private fun single(l: Layout) = LayoutBox(l.height, l.width, arrayOf(l), intArrayOf(0, 0))

    private fun textBox(b: TextBlock): TextBox {
        if (b.marker == null) return single(layout(b.rich, b.role, dims.textWidth))
        val text = layout(b.rich, b.role, dims.textWidth - dims.indent)
        val marker = layout(RichText.plain(b.marker), b.role, dims.indent)
        return LayoutBox(text.height, dims.textWidth, arrayOf(marker, text), intArrayOf(0, 0, dims.indent, 0))
    }

    private fun tableBox(b: TableBlock): TextBox {
        val cols = b.rows.maxOf { it.size }
        val colWidth = dims.textWidth / cols
        val parts = ArrayList<Layout>(cols * b.rows.size)
        val xy = ArrayList<Int>(cols * b.rows.size * 2)
        var y = 0
        for (row in b.rows) {
            var height = 0
            for ((c, text) in row.withIndex()) {
                val l = layout(text, Role.CELL, colWidth - dims.gap)
                parts += l
                xy += c * colWidth
                xy += y + dims.gap
                height = maxOf(height, l.height)
            }
            y += height + 2 * dims.gap
        }
        return LayoutBox(y, dims.textWidth, parts.toTypedArray(), xy.toIntArray())
    }
}
