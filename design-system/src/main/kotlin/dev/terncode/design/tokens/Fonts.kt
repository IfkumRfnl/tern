package dev.terncode.design.tokens

import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.graphics.fonts.Font
import androidx.compose.ui.text.font.AndroidFont
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontLoadingStrategy
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import dev.terncode.design.R
import dev.terncode.design.traceSection
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.abs
import android.graphics.fonts.FontFamily as PlatformFamily

/**
 * Geist (variable, 400 / 500 / 600) and OpenMono (400 / 600, OpenCode's code font), each built once. [preload] builds them on its own thread;
 * whoever needs one earlier waits for it, so text is never laid out with a stand-in font.
 *
 * The weights are set with `Font.Builder.setFontVariationSettings`. Compose's `Font(res, variationSettings = ...)`
 * sets them on a Paint and takes that Paint's typeface back, which with target SDK 36 on Android 16 does not carry
 * them: every weight is drawn as 400 (evidence/T-0201/font-widths.json).
 */
object Fonts {
    private val geist = Faces(intArrayOf(400, 500, 600), "sans-serif") { res, weight ->
        Font.Builder(geistFile(res)).setFontVariationSettings("'wght' $weight").setWeight(weight).build()
    }

    /** Each weight is a file of its own: who needs one does not wait for the other. */
    private val mono = Faces(intArrayOf(400, 600), "monospace") { res, weight ->
        val id = if (weight == 400) R.font.tern_mono else R.font.tern_mono_semibold
        Font.Builder(read(res, id)).setWeight(weight).build()
    }
    private var file: ByteBuffer? = null

    val ui: FontFamily = geist.family
    val code: FontFamily = mono.family

    /** How long the preload thread worked, for the evidence log. Zero until it is done. */
    @Volatile
    var loadMicros = 0L
        private set

    /** Call once from `Application.onCreate`. Returns at once. */
    fun preload(context: Context) {
        val res = context.resources
        Thread({
            val t0 = System.nanoTime()
            // In the order the inbox needs them; nothing of it is set in the code font's 600.
            for (weight in intArrayOf(400, 500, 600)) geist.face(res, weight)
            for (weight in intArrayOf(400, 600)) mono.face(res, weight)
            loadMicros = (System.nanoTime() - t0) / 1000
        }, "tern-fonts").start()
    }

    /** For text drawn without Compose. Any thread. */
    fun ui(res: Resources, weight: Int): Typeface = geist.face(res, weight)

    fun code(res: Resources, weight: Int): Typeface = mono.face(res, weight)

    /** One copy of the file, shared by the weights. */
    private fun geistFile(res: Resources): ByteBuffer = synchronized(this) {
        (file ?: read(res, R.font.tern_geist).also { file = it }).duplicate()
    }

    private fun read(res: Resources, id: Int): ByteBuffer = res.openRawResource(id).use { input ->
        val bytes = input.readBytes()
        ByteBuffer.allocateDirect(bytes.size).apply { put(bytes); flip() }
    }
}

/** The weights of one family, each built at most once and for itself. */
private class Faces(private val weights: IntArray, private val fallback: String, private val build: (Resources, weight: Int) -> Font) {
    private val built = AtomicReferenceArray<Typeface>(weights.size)
    private val locks = Array(weights.size) { Any() }

    val family = FontFamily(weights.map { Face(it) })

    fun face(res: Resources, weight: Int): Typeface {
        val i = weights.indices.minBy { abs(weights[it] - weight) }
        return built[i] ?: synchronized(locks[i]) { built[i] ?: create(res, weights[i]).also { built[i] = it } }
    }

    private fun create(res: Resources, weight: Int): Typeface = traceSection("tern font $fallback $weight") {
        val family = PlatformFamily.Builder(build(res, weight)).build()
        Typeface.CustomFallbackBuilder(family).setSystemFallback(fallback).build()
    }

    private inner class Face(w: Int) : AndroidFont(FontLoadingStrategy.Blocking, Loader, FontVariation.Settings()) {
        override val weight = FontWeight(w)
        override val style = FontStyle.Normal
        val faces get() = this@Faces
    }

    private object Loader : AndroidFont.TypefaceLoader {
        override fun loadBlocking(context: Context, font: AndroidFont): Typeface {
            val face = font as Face
            return face.faces.face(context.resources, face.weight.weight)
        }

        override suspend fun awaitLoad(context: Context, font: AndroidFont) = loadBlocking(context, font)
    }
}
