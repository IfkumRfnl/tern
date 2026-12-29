package dev.terncode.design.picture

import kotlin.math.roundToInt

/*
 * The intrinsic size is ported from T3 Code at 2fe9f932 (MIT, see NOTICE): `resolveSvgImageSize` in
 * apps/mobile/src/features/threads/markdownImageSize.ts.
 */

/** How large an SVG is and how large it is drawn. Pure, so it is tested without a phone; [SvgRaster] draws it. */
object SvgSize {
    /** The most SVG text that is read: 2 MB. */
    const val MOST_TEXT = 2 shl 20

    /** The most elements: more is no picture for a message. */
    const val MOST_ELEMENTS = 20_000

    /** T3's place for a picture without a size (a 480 wide 16:9 frame), in CSS pixels. */
    val FRAME = 480f to 270f

    private val UNITS = mapOf("" to 1f, "px" to 1f, "in" to 96f, "cm" to 96f / 2.54f, "mm" to 96f / 25.4f, "q" to 96f / 101.6f, "pt" to 96f / 72f, "pc" to 16f)
    private val DIMENSION = Regex("^\\s*(\\+?(?:\\d+(?:\\.\\d+)?|\\.\\d+)(?:e[+-]?\\d+)?)(px|in|cm|mm|q|pt|pc)?\\s*$", RegexOption.IGNORE_CASE)
    private val ROOT = Regex("<svg(?=[\\s/>])[^>]*>", RegexOption.IGNORE_CASE)

    /** The root's `width`, `height` and `viewBox` as written; null when there is no `<svg>` element. */
    fun rootOf(text: String): Map<String, String>? {
        val tag = ROOT.find(text)?.value ?: return null
        val out = HashMap<String, String>()
        for (name in listOf("width", "height", "viewBox")) {
            Regex("\\s$name\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").find(tag)?.let { out[name] = it.groupValues[1].ifEmpty { it.groupValues[2] } }
        }
        return out
    }

    /** `resolveSvgImageSize`: CSS pixels; null when neither a size nor a `viewBox` says it. Percentages need a viewport, so the `viewBox` is taken then. */
    fun intrinsic(width: String?, height: String?, viewBox: String?): Pair<Float, Float>? {
        val w = dimension(width)
        val h = dimension(height)
        if (w.isFinite() && h.isFinite() && w > 0 && h > 0) return w to h
        val box = viewBox?.trim()?.split(Regex("[\\s,]+"))?.map { it.toFloatOrNull() ?: Float.NaN }.orEmpty()
        if (box.size != 4 || !box.all { it.isFinite() } || box[2] <= 0 || box[3] <= 0) return null
        if (w.isFinite() && w > 0) return w to w * box[3] / box[2]
        if (h.isFinite() && h > 0) return h * box[2] / box[3] to h
        return box[2] to box[3]
    }

    private fun dimension(value: String?): Float {
        val match = value?.let { DIMENSION.find(it) } ?: return Float.NaN
        return (match.groupValues[1].toFloatOrNull() ?: return Float.NaN) * UNITS.getValue(match.groupValues[2].lowercase())
    }

    /**
     * The bitmap for an SVG of [intrinsic] CSS pixels (T3's 480 by 270 frame when it has none): as large as it is shown on a
     * screen of [density], so that it stands in a message as large as T3 shows it; smaller when the shorter side is longer
     * than [side] or the longer one than [largest], as other pictures are. [grow]: as large as [side] then, also when it is
     * smaller, for a page that shows only it.
     */
    fun pixels(intrinsic: Pair<Float, Float>?, side: Int, density: Float, largest: Float, grow: Boolean = false): Pair<Int, Int> {
        val (w, h) = intrinsic ?: FRAME
        val natW = w * density
        val natH = h * density
        val scale = minOf(if (grow) Float.MAX_VALUE else 1f, side / minOf(natW, natH), largest / maxOf(natW, natH))
        return maxOf(1, (natW * scale).roundToInt()) to maxOf(1, (natH * scale).roundToInt())
    }

    /** What starts as SVG text: `<svg`, or an XML declaration, comments or a doctype before it. */
    fun looksLikeSvg(head: ByteArray): Boolean {
        val text = String(head, Charsets.UTF_8).removePrefix("\uFEFF").trimStart()
        if (text.startsWith("<svg", ignoreCase = true)) return true
        val opens = text.startsWith("<?xml", ignoreCase = true) || text.startsWith("<!--") || text.startsWith("<!doctype svg", ignoreCase = true)
        return opens && ROOT.containsMatchIn(text)
    }

    /** Elements, counted by their opening `<` and a name: a bound before anything is parsed. */
    fun elements(text: String): Int {
        var n = 0
        var at = text.indexOf('<')
        while (at >= 0 && at + 1 < text.length) {
            if (text[at + 1].isLetter()) n++
            at = text.indexOf('<', at + 1)
        }
        return n
    }
}
