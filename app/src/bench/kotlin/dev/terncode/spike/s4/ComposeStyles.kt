@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.terncode.spike.s4

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.terncode.R

private fun variable(res: Int, weight: Int, axis: Int = weight) =
    Font(res, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(axis)))

internal const val CODE_FEATURES = "liga 0, calt 0"

/** Type tokens of PLAN.md 3.9 for Compose text. One instance per theme, every style object shared. */
internal class ComposeStyles(p: Palette) {
    private val geist = FontFamily(
        variable(R.font.geist, 400), variable(R.font.geist, 500), variable(R.font.geist, 600),
    )
    private val mono = FontFamily(Font(R.font.iosevka_regular, FontWeight(400)))
    private val primary = Color(p.textPrimary)

    private val body = TextStyle(primary, 16.sp, FontWeight(400), fontFamily = geist, lineHeight = 24.sp)
    private val h1 = TextStyle(
        primary, 22.sp, FontWeight(600), fontFamily = geist, lineHeight = 28.sp, letterSpacing = (-0.3).sp,
    )
    private val h2 = TextStyle(
        primary, 17.sp, FontWeight(600), fontFamily = geist, lineHeight = 22.sp, letterSpacing = (-0.2).sp,
    )
    private val label = TextStyle(
        Color(p.textSecondary), 13.sp, FontWeight(500), fontFamily = geist, lineHeight = 18.sp,
        fontFeatureSettings = "tnum",
    )
    private val cell = TextStyle(primary, 13.sp, FontWeight(400), fontFamily = geist, lineHeight = 18.sp)
    private val code = TextStyle(
        primary, 14.sp, FontWeight(400), fontFamily = mono, lineHeight = 19.sp, fontFeatureSettings = CODE_FEATURES,
    )

    private val spans = Array(Span.COUNT) { SpanStyle() }.also {
        it[Span.BOLD] = SpanStyle(fontWeight = FontWeight(600))
        it[Span.CODE] = SpanStyle(fontFamily = mono, fontSize = 1.02.em, fontFeatureSettings = CODE_FEATURES)
        it[Span.LINK] = SpanStyle(color = Color(p.accent))
        it[Span.KEY] = SpanStyle(color = Color(p.synKey))
        it[Span.STR] = SpanStyle(color = Color(p.synStr))
        it[Span.NUM] = SpanStyle(color = Color(p.synNum))
        it[Span.FN] = SpanStyle(color = Color(p.synFn))
        it[Span.COM] = SpanStyle(color = Color(p.synCom))
        it[Span.ADD] = SpanStyle(color = Color(p.addText))
        it[Span.DEL] = SpanStyle(color = Color(p.delText))
        it[Span.H1] = SpanStyle(fontSize = 22.sp, fontWeight = FontWeight(600), letterSpacing = (-0.3).sp)
        it[Span.H2] = SpanStyle(fontSize = 17.sp, fontWeight = FontWeight(600), letterSpacing = (-0.2).sp)
        it[Span.MONO] = SpanStyle(fontFamily = mono, fontSize = 14.sp, fontFeatureSettings = CODE_FEATURES)
    }

    fun style(role: Role): TextStyle = when (role) {
        Role.BODY -> body
        Role.H1 -> h1
        Role.H2 -> h2
        Role.LABEL -> label
        Role.CELL -> cell
        Role.CODE -> code
    }

    /** Builds once and keeps the result on the text; callers do this off the main thread ahead of use. */
    fun annotate(r: RichText): AnnotatedString = r.annotated ?: build(r).also { r.annotated = it }

    fun prepare(b: Block) {
        when (b) {
            is TextBlock -> annotate(b.rich)
            is CodeBlock -> annotate(b.code)
            is TableBlock -> for (row in b.rows) for (c in row) annotate(c)
            is UserBlock -> annotate(b.rich)
            is WorkBlock -> annotate(b.rich)
            is ImageBlock -> Unit
        }
    }

    private fun build(r: RichText): AnnotatedString {
        val n = r.spans.size / 3
        if (n == 0) return AnnotatedString(r.text)
        val list = ArrayList<AnnotatedString.Range<SpanStyle>>(n)
        for (i in 0 until n) {
            val at = i * 3
            list += AnnotatedString.Range(spans[r.spans[at + 2]], r.spans[at], r.spans[at + 1])
        }
        return AnnotatedString(r.text, list)
    }
}
