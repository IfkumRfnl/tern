package dev.terncode.design.gallery

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.terncode.design.R
import dev.terncode.design.icons.IconShape
import dev.terncode.design.icons.Icons
import dev.terncode.design.tokens.Fonts
import dev.terncode.design.tokens.Type
import org.json.JSONObject

private const val SAMPLE = "Hamburgefonstiv 0123456789 Tern Code"

/** Proof of the font finding: the same text at 400, 500 and 600 through the old route and through [Fonts]. */
internal fun measureFonts(context: Context) {
    val density = Density(context)
    val measurer = TextMeasurer(createFontFamilyResolver(context), LocaleList("en-US"), density, LayoutDirection.Ltr)
    val old = oldFamily()
    val out = JSONObject().put("kind", "font-widths").put("sample", SAMPLE).put("sp", 22)
        .put("weightAdjustment", context.resources.configuration.fontWeightAdjustment)
    for (w in intArrayOf(400, 500, 600)) {
        fun width(f: FontFamily) =
            measurer.measure(SAMPLE, TextStyle(fontSize = 22.sp, fontWeight = FontWeight(w), fontFamily = f)).multiParagraph.maxIntrinsicWidth
        out.put("composeResource$w", width(old).toDouble()).put("fonts$w", width(Fonts.ui).toDouble())
        out.put("type$w", measurer.measure(SAMPLE, Type.ui(22f, 28f, w)).multiParagraph.maxIntrinsicWidth.toDouble())
    }
    for (w in intArrayOf(400, 600)) {
        val p = Paint().apply { typeface = Fonts.code(context.resources, w); textSize = 100f }
        out.put("iosevkaCell$w", p.measureText("0").toDouble())
    }
    evidence(out.put("fontsLoadMicros", Fonts.loadMicros))
    paintRoute(context, out)
}

@OptIn(ExperimentalTextApi::class)
private fun oldFamily(): FontFamily {
    fun f(w: Int) = Font(R.font.tern_geist, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w)))
    return FontFamily(f(400), f(500), f(600))
}

/** What Compose does inside, step by step: is the weight on the Paint, and is it on the Typeface it hands back? */
private fun paintRoute(context: Context, old: JSONObject) {
    val paint = Paint()
    val base = context.resources.getFont(R.font.tern_geist)
    paint.typeface = base
    paint.textSize = 100f
    val plain = paint.measureText(SAMPLE)
    val accepted = paint.setFontVariationSettings("'wght' 600")
    val onPaint = paint.measureText(SAMPLE)
    val taken = Paint().apply { typeface = paint.typeface; textSize = 100f }.measureText(SAMPLE)
    evidence(
        JSONObject().put("kind", "font-paint-route").put("plain", plain.toDouble()).put("accepted", accepted)
            .put("onThatPaint", onPaint.toDouble()).put("typefaceTakenBack", taken.toDouble())
            .put("sameTypefaceObject", paint.typeface === base).put("geist600", old.optDouble("fonts600")),
    )
}

/** First use of twelve icons: paths built in code against vector drawables from resources. Each runs once per process. */
internal fun measureIcons(context: Context, way: String) {
    val bitmap = Bitmap.createBitmap(55, 55, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val t0 = System.nanoTime()
    if (way == "xml") {
        for (id in COMPARED_XML) context.getDrawable(id)!!.apply { setBounds(0, 0, 55, 55) }.draw(canvas)
    } else {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.7f }
        canvas.scale(55 / 24f, 55 / 24f)
        for (s in COMPARED) canvas.drawPath(PathParser().parsePathString(s.data).toPath().asAndroidPath(), paint)
    }
    evidence(JSONObject().put("kind", "icons").put("way", way).put("count", 12).put("micros", (System.nanoTime() - t0) / 1000))
}

private val COMPARED: List<IconShape> = listOf(
    Icons.Back, Icons.More, Icons.Gear, Icons.Search, Icons.Compose, Icons.Threads,
    Icons.PullRequest, Icons.Plus, Icons.ArrowUp, Icons.Clock, Icons.Globe, Icons.Cube,
)
private val COMPARED_XML = intArrayOf(
    R.drawable.tern_cmp_back, R.drawable.tern_cmp_more, R.drawable.tern_cmp_gear, R.drawable.tern_cmp_search,
    R.drawable.tern_cmp_compose, R.drawable.tern_cmp_threads, R.drawable.tern_cmp_pr, R.drawable.tern_cmp_plus,
    R.drawable.tern_cmp_up, R.drawable.tern_cmp_clock, R.drawable.tern_cmp_globe, R.drawable.tern_cmp_cube,
)
