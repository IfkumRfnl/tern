package dev.terncode.feature.thread.text

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.StrikethroughSpan
import android.text.style.UnderlineSpan
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Theme
import dev.terncode.design.tokens.Type
import dev.terncode.feature.thread.model.RText
import dev.terncode.markdown.Style
import dev.terncode.markdown.Target
import dev.terncode.markdown.TargetKind
import kotlin.math.max

/** The spans of rich text, made once for a look. */
internal class Spans(faces: Faces, theme: Theme, density: Float) {
    val strong = FaceSpan(faces.semibold)
    val emphasis = SlantSpan
    val code = FaceSpan(faces.code, CODE_SCALE, Type.CODE_FEATURES)
    val codeStrong = FaceSpan(faces.codeBold, CODE_SCALE, Type.CODE_FEATURES)
    val link = Coloured(theme.accent.text)

    /** Code in a sentence is quieter monospace, as in T3: no box around it (2026-12-03). */
    val codeInk = Coloured(theme.text.secondary)
    val html = Coloured(theme.text.tertiary)

    /** What a message points to, as T3's chips: a file, a thread. */
    val fileChip = ChipLook(ChipLook.MENTION, theme.bg.base, density, Icons.File)
    val folderChip = ChipLook(ChipLook.MENTION, theme.bg.base, density, Icons.Folder)
    val threadChip = ChipLook(ChipLook.THREAD, theme.bg.base, density, Icons.Thought)

    /** The mark before a link to GitHub, in the link's colour, as T3's `markdownLinkIcon`. */
    val forge = theme.accent.text.toArgb()

    class Coloured(color: Color) {
        private val argb = color.toArgb()

        /** A text may not hold the same span twice. */
        fun span() = ForegroundColorSpan(argb)
    }

    companion object {
        /** [Type.codeInline] */
        const val CODE_SCALE = 0.9f
    }
}

internal class FaceSpan(private val face: Typeface, private val scale: Float = 1f, private val features: String? = null) : MetricAffectingSpan() {
    override fun updateMeasureState(p: TextPaint) = apply(p)
    override fun updateDrawState(p: TextPaint) = apply(p)

    private fun apply(p: TextPaint) {
        p.typeface = face
        if (scale != 1f) p.textSize *= scale
        if (features != null) p.fontFeatureSettings = features
    }

    fun again() = FaceSpan(face, scale, features)
}

/** Geist has no italics: slanted, as a browser does. */
private class SlantedSpan : MetricAffectingSpan() {
    override fun updateMeasureState(p: TextPaint) = apply(p)
    override fun updateDrawState(p: TextPaint) = apply(p)

    private fun apply(p: TextPaint) {
        p.textSkewX = -0.25f
    }
}

internal object SlantSpan {
    fun span(): Any = SlantedSpan()
}

/** Every line is as high as it says, whatever stands in it, with its letters in the same place. */
private class LineSpan(private val ink: Ink) : LineHeightSpan {
    override fun chooseHeight(text: CharSequence?, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        fm.ascent = -ink.baseline
        fm.top = fm.ascent
        fm.descent = ink.line - ink.baseline
        fm.bottom = fm.descent
    }
}

/** A place in a text that can be tapped. */
internal class Hot(val from: Int, val to: Int, val target: Target)

/** Where each run of an [RText] stands in the shaped text, so a part of it can be given back as Markdown. */
internal class Runs(val source: RText, val starts: IntArray, val ends: IntArray, val inChip: BooleanArray)

/** Shaped text. Made and drawn on any thread, one at a time. */
internal class Words(val layout: StaticLayout, val hots: List<Hot>, private val edge: Float, private val runs: Runs? = null) {
    val height: Int get() = layout.height

    /** The characters from [from] to [to] as they read; a mark that only stands for a picture is left out. */
    fun plain(from: Int, to: Int): String = layout.text.subSequence(from, to).toString().replace(MARK.toString(), "")

    /** Where [from] to [to] of the source stand here; a chip is all of it, as its label is not what was written. */
    fun shownAt(from: Int, to: Int): Pair<Int, Int> {
        val r = runs ?: return from to to
        var a = -1
        var b = -1
        for (run in 0 until r.source.runCount) {
            val s = r.source.start(run)
            val e = r.source.end(run)
            if (e <= from && !(from == to && e == from) || s >= maxOf(to, from + 1)) continue
            if (a < 0) a = if (r.inChip[run]) r.starts[run] else r.starts[run] + (from - s).coerceAtLeast(0)
            b = if (r.inChip[run]) r.ends[run] else r.starts[run] + (minOf(to, e) - s).coerceAtLeast(0)
        }
        return if (a < 0) 0 to 0 else a to maxOf(a, b)
    }

    /** The place in the source of the character at [at]. */
    fun sourceAt(at: Int): Int {
        val r = runs ?: return at
        for (run in 0 until r.source.runCount) if (at < r.ends[run]) return if (r.inChip[run] || at < r.starts[run]) r.source.start(run) else r.source.start(run) + at - r.starts[run]
        return r.source.text.length
    }

    /** The same as Markdown: emphasis, code and links as they were written. */
    fun markdown(from: Int, to: Int): String {
        val r = runs ?: return plain(from, to)
        val text = layout.text
        val out = StringBuilder()
        var link: Target? = null
        for (run in 0 until r.source.runCount) {
            val a = max(from, r.starts[run])
            val b = minOf(to, r.ends[run])
            if (a >= b) continue
            val target = r.source.target(run)
            if (target !== link) {
                link?.let { out.append("](").append(it.href).append(')') }
                if (target != null) out.append('[')
                link = target
            }
            val whole = a == r.starts[run] && b == r.ends[run]
            val words = if (r.inChip[run] && whole) r.source.text.substring(r.source.start(run), r.source.end(run)) else text.substring(a, b)
            out.append(wrapped(words, r.source.style(run)))
        }
        link?.let { out.append("](").append(it.href).append(')') }
        return out.toString()
    }

    /** Markers around the words, with the white space at their ends left outside, where Markdown needs it. */
    private fun wrapped(words: String, style: Int): String {
        if (words.isBlank() || style == 0) return words
        val lead = words.takeWhile { it.isWhitespace() }
        val tail = words.takeLastWhile { it.isWhitespace() }
        var core = words.substring(lead.length, words.length - tail.length)
        if (style and Style.CODE != 0) {
            val ticks = "`".repeat((TICKS.findAll(core).maxOfOrNull { it.value.length } ?: 0) + 1)
            val pad = if (core.startsWith('`') || core.endsWith('`')) " " else ""
            core = "$ticks$pad$core$pad$ticks"
        } else {
            if (style and Style.STRONG != 0) core = "**$core**"
            if (style and Style.EMPHASIS != 0) core = "_${core}_"
        }
        if (style and Style.STRIKE != 0) core = "~~$core~~"
        return lead + core + tail
    }

    fun draw(c: Canvas, x: Float, y: Float) {
        c.translate(x, y)
        layout.draw(c)
        c.translate(-x, -y)
    }

    fun targetAt(x: Float, y: Float): Target? {
        if (hots.isEmpty() || y < 0 || y >= layout.height) return null
        val line = layout.getLineForVertical(y.toInt())
        if (x < layout.getLineLeft(line) - edge || x > layout.getLineRight(line) + edge) return null
        val at = layout.getOffsetForHorizontal(line, x)
        return hots.firstOrNull { at in it.from..it.to }?.target
    }
}

/** Shapes text. Any thread. */
internal class Writer(private val look: Look) {
    /** A CSS pixel border on this screen. */
    private val edge = max(1f, look.px(1f).toFloat())

    fun write(text: RText, ink: Ink, width: Int): Words {
        val built = Built(text)
        return Words(layout(spanned(built, ink), ink, width), built.hots, edge, Runs(text, built.starts, built.ends, built.inChip))
    }

    /** Text that has its colours already. */
    fun coloured(text: SpannableString, ink: Ink, width: Int): Words {
        text.setSpan(LineSpan(ink), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return Words(layout(text, ink, width), emptyList(), edge)
    }

    /** One line, with an ellipsis where it does not fit; [head] keeps its end (a path). */
    fun line(text: CharSequence, ink: Ink, width: Int, head: Boolean = false): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, ink.paint, max(0, width))
            .setMaxLines(1)
            .setEllipsize(if (head) TextUtils.TruncateAt.START else TextUtils.TruncateAt.END)
            .setEllipsizedWidth(max(0, width))
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(false)
            .build()

    private fun layout(text: CharSequence, ink: Ink, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, ink.paint, max(1, width))
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(false)
            .build()

    /** Where a chip stands, and how it looks. */
    private class Chip(val from: Int, var to: Int, val target: Target, val look: ChipLook)

    /**
     * The text, and where everything is in it. A file a link or code names stands as its chip's label; a thread stands
     * in its chip; a link to a forge has its mark before it.
     */
    private inner class Built(val source: RText) {
        val text = StringBuilder(source.text.length + 8)
        val starts = IntArray(source.runCount)
        val ends = IntArray(source.runCount)
        val inChip = BooleanArray(source.runCount)
        val chips = ArrayList<Chip>(0)
        val marks = ArrayList<Int>(0)
        val hots = ArrayList<Hot>(0)

        init {
            for (run in 0 until source.runCount) add(run)
        }

        private fun add(run: Int) {
            val outer = text.length
            var target = source.target(run)
            val style = source.style(run)
            val raw = source.text.substring(source.start(run), source.end(run))
            val last = hots.lastOrNull()
            val same = target != null && last != null && last.target === target && last.to == outer
            val file = when {
                target != null -> if (target.kind == TargetKind.LINK && style and Style.IMAGE == 0) FileRefs.ofHref(target.href) else null
                style and Style.CODE != 0 -> FileRefs.ofCode(raw)
                else -> null
            }
            if (file != null && target == null) target = Target(TargetKind.LINK, raw.trim(), null)
            val chip = when {
                file != null -> if (file.folder) look.spans.folderChip else look.spans.fileChip
                target?.kind == TargetKind.THREAD -> look.spans.threadChip
                else -> null
            }
            if (!same && chip == null && target?.kind == TargetKind.LINK && Forges.markOf(target.href) != null) {
                marks += text.length
                text.append(MARK).append(JOINER)
            }
            starts[run] = text.length
            when {
                file == null -> text.append(raw)
                !same -> text.append(file.label)
            }
            ends[run] = text.length
            if (chip != null) {
                inChip[run] = true
                val open = chips.lastOrNull()
                if (same && open != null && open.target === target) open.to = text.length else chips += Chip(outer, text.length, target!!, chip)
            }
            if (target == null) return
            if (same) hots[hots.size - 1] = Hot(last!!.from, text.length, target) else hots += Hot(outer, text.length, target)
        }
    }

    private fun spanned(b: Built, ink: Ink): SpannableString {
        val out = SpannableString(b.text)
        for (run in 0 until b.source.runCount) if (!b.inChip[run]) {
            // The words of a quote are read, not marked: quieter than the user's own.
            if (b.source.target(run)?.kind == TargetKind.CITATION) out.setSpan(look.spans.codeInk.span(), b.starts[run], b.ends[run], EXACT)
            else style(out, b.source.style(run), b.starts[run], b.ends[run])
        }
        for (c in b.chips) if (c.to > c.from) out.setSpan(ChipSpan(c.look), c.from, c.to, EXACT)
        for (at in b.marks) out.setSpan(MarkSpan(look.spans.forge, Forges.GITHUB), at, at + 1, EXACT)
        out.setSpan(LineSpan(ink), 0, out.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        return out
    }

    private fun style(out: SpannableString, style: Int, from: Int, to: Int) {
        if (style == 0 || from == to) return
        val spans = look.spans
        val strong = style and Style.STRONG != 0
        when {
            style and Style.CODE != 0 -> {
                out.setSpan((if (strong) spans.codeStrong else spans.code).again(), from, to, EXACT)
                if (style and (Style.LINK or Style.MENTION or Style.IMAGE) == 0) out.setSpan(spans.codeInk.span(), from, to, EXACT)
            }
            strong -> out.setSpan(spans.strong.again(), from, to, EXACT)
        }
        if (style and Style.EMPHASIS != 0) out.setSpan(spans.emphasis.span(), from, to, EXACT)
        // T3 underlines a plain link; what stands as a chip or a picture has a look of its own.
        if (style and Style.LINK != 0 && style and (Style.MENTION or Style.IMAGE) == 0) out.setSpan(UnderlineSpan(), from, to, EXACT)
        if (style and Style.STRIKE != 0) out.setSpan(StrikethroughSpan(), from, to, EXACT)
        if (style and (Style.LINK or Style.MENTION or Style.IMAGE) != 0) out.setSpan(spans.link.span(), from, to, EXACT)
        else if (style and Style.HTML != 0) out.setSpan(spans.html.span(), from, to, EXACT)
    }

    private companion object {
        const val EXACT = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
    }
}

/** Stands for the mark before a forge's link: it is replaced, so it is never seen, and it is not copied. */
private const val MARK = '\uFFFC'

/** No line ends between the mark and its link: the mark would be left alone on the line above a long address. */
private const val JOINER = '\u2060'

private val TICKS = Regex("`+")
