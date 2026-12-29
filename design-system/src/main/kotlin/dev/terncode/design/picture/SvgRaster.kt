package dev.terncode.design.picture

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import com.caverock.androidsvg.SVGExternalFileResolver
import java.io.File

/**
 * An SVG picture drawn into a bitmap by AndroidSVG (the user's yes, 2026-12-06), as T3's app draws one in a message. Never
 * on the main thread. Nothing outside the text is read: no pictures, style sheets or fonts it names ([Nowhere]), no XML
 * entities. Too much text, too many elements or too long drawing, and anything that goes wrong: null, as a picture that
 * did not come.
 */
object SvgRaster {
    /** The longest a picture may take to draw. */
    private const val MOST_NANOS = 3_000_000_000L

    /** Draws nothing it is not given. Registered before any SVG is read, for the whole app. */
    internal object Nowhere : SVGExternalFileResolver() {
        override fun resolveFont(fontFamily: String?, fontWeight: Int, fontStyle: String?): Typeface? = null
        override fun resolveImage(filename: String?): Bitmap? = null
        override fun isFormatSupported(mimeType: String?): Boolean = false
        override fun resolveCSSStyleSheet(url: String?): String? = null
    }

    private val ready: Unit by lazy {
        SVG.registerExternalFileResolver(Nowhere)
        SVG.setInternalEntitiesEnabled(false)
    }

    /** [file] as a bitmap, [side] and [largest] as [SvgSize.pixels]; null for what is no SVG or too much of one. */
    fun decode(file: File, side: Int, largest: Float): Bitmap? = try {
        if (file.length() > SvgSize.MOST_TEXT) null else render(file.readText(Charsets.UTF_8), side, largest)
    } catch (_: Throwable) {
        null
    }

    /** [text] as a bitmap, [grow] as [SvgSize.pixels]; null for what is no SVG or too much of one. */
    fun render(text: String, side: Int, largest: Float, density: Float? = null, grow: Boolean = false): Bitmap? = try {
        renderOrThrow(text, side, largest, density ?: Resources.getSystem().displayMetrics.density, grow)
    } catch (_: Throwable) {
        // Malformed, too large, out of memory, too slow, or a fault of the library: no picture.
        null
    }

    private fun renderOrThrow(text: String, side: Int, largest: Float, density: Float, grow: Boolean): Bitmap? {
        if (text.length > SvgSize.MOST_TEXT || SvgSize.elements(text) > SvgSize.MOST_ELEMENTS) return null
        val root = SvgSize.rootOf(text) ?: return null
        ready
        val svg = SVG.getFromString(text)
        val intrinsic = SvgSize.intrinsic(root["width"], root["height"], root["viewBox"])
        val (w, h) = SvgSize.pixels(intrinsic, side, density, largest, grow)
        // Drawn to fill the bitmap: a view box from its size when it has none, and the root as large as the bitmap.
        if (svg.documentViewBox == null) (intrinsic ?: SvgSize.FRAME).let { (iw, ih) -> svg.setDocumentViewBox(0f, 0f, iw, ih) }
        svg.setDocumentWidth("100%")
        svg.setDocumentHeight("100%")
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            svg.renderToCanvas(Watched(bitmap, System.nanoTime() + MOST_NANOS), RenderOptions().viewPort(0f, 0f, w.toFloat(), h.toFloat()))
        } catch (t: Throwable) {
            bitmap.recycle()
            throw t
        }
        return bitmap
    }

    /** Stops a drawing that takes too long: AndroidSVG saves the canvas for every element it draws. */
    private class Watched(bitmap: Bitmap, private val until: Long) : Canvas(bitmap) {
        private fun check() {
            if (System.nanoTime() > until) throw TooLong()
        }

        override fun save(): Int = check().let { super.save() }
        override fun saveLayer(bounds: RectF?, paint: Paint?): Int = check().let { super.saveLayer(bounds, paint) }

        // The old forms, which AndroidSVG calls.
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun saveLayer(bounds: RectF?, paint: Paint?, saveFlags: Int): Int = check().let { super.saveLayer(bounds, paint, saveFlags) }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun saveLayerAlpha(bounds: RectF?, alpha: Int, saveFlags: Int): Int = check().let { super.saveLayerAlpha(bounds, alpha, saveFlags) }

        override fun drawPath(path: Path, paint: Paint) = check().also { super.drawPath(path, paint) }
    }

    private class TooLong : RuntimeException()
}
