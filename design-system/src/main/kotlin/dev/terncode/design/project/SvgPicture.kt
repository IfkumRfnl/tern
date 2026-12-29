package dev.terncode.design.project

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader

/**
 * An SVG favicon drawn into a square bitmap with Android's own canvas: no library (the user's choice, 2026-12-02). What it
 * does not know (text, filters, masks, patterns, clip paths) is left out of the picture rather than guessed at.
 */
object SvgPicture {
    /** Null for what cannot be read as SVG, or draws nothing. */
    fun render(source: String, side: Int): Bitmap? {
        val root = SvgXml.parse(source) ?: return null
        val rules = ArrayList<Pair<String, Map<String, String>>>()
        val ids = HashMap<String, SvgNode>()
        collect(root, rules, ids)
        val box = Numbers(root.attrs["viewBox"].orEmpty()).all().takeIf { it.size == 4 && it[2] > 0 && it[3] > 0 }
            ?: listOf(0f, 0f, length(root.attrs["width"]) ?: 0f, length(root.attrs["height"]) ?: 0f).takeIf { it[2] > 0 && it[3] > 0 }
            ?: return null
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // xMidYMid meet.
        val scale = minOf(side / box[2], side / box[3])
        val top = Affine(scale, 0f, 0f, scale, (side - box[2] * scale) / 2 - box[0] * scale, (side - box[3] * scale) / 2 - box[1] * scale)
        val drawer = Drawer(canvas, rules, ids)
        drawer.node(root, top, Style(), 0)
        return if (drawer.drew) bitmap else null
    }

    private fun collect(n: SvgNode, rules: MutableList<Pair<String, Map<String, String>>>, ids: MutableMap<String, SvgNode>) {
        if (n.name == "style") rules += SvgCss.parse(n.text)
        n.attrs["id"]?.let { ids.putIfAbsent(it, n) }
        for (c in n.children) collect(c, rules, ids)
    }

    private fun length(v: String?): Float? = v?.trim()?.removeSuffix("px")?.toFloatOrNull()

    /** What children take from their parents, and what is the element's own. */
    private data class Style(
        val fill: String = "black",
        val fillOpacity: Float = 1f,
        val fillRule: String = "nonzero",
        val stroke: String = "none",
        val strokeOpacity: Float = 1f,
        val strokeWidth: Float = 1f,
        val cap: String = "butt",
        val join: String = "miter",
        val opacity: Float = 1f,
    )

    private class Drawer(val canvas: Canvas, val rules: List<Pair<String, Map<String, String>>>, val ids: Map<String, SvgNode>) {
        var drew = false

        fun node(n: SvgNode, parent: Affine, inherited: Style, depth: Int) {
            if (depth > MAX_DEPTH) return
            when (n.name) {
                "defs", "style", "title", "desc", "metadata", "linearGradient", "radialGradient", "clipPath", "mask", "pattern", "symbol", "filter", "text", "script" -> return
            }
            val props = props(n)
            if (props["display"] == "none" || props["visibility"] == "hidden") return
            val style = styleOf(props, inherited)
            val m = parent * Affine.parse(n.attrs["transform"])
            when (n.name) {
                "svg", "g", "a", "switch" -> for (c in n.children) node(c, m, style, depth + 1)
                "use" -> {
                    val ref = (n.attrs["href"] ?: n.attrs["xlink:href"])?.removePrefix("#")
                    val target = ref?.let(ids::get) ?: return
                    val at = Affine(e = num(n.attrs["x"]), f = num(n.attrs["y"]))
                    if (target.name == "symbol") for (c in target.children) node(c, m * at, style, depth + 1) else node(target, m * at, style, depth + 1)
                }
                else -> shape(n)?.let { paint(it, n, m, style) }
            }
        }

        /** Presentation attributes, then the rules of `<style>`, then the element's own `style`: later wins, as in CSS. */
        private fun props(n: SvgNode): Map<String, String> {
            val out = HashMap<String, String>()
            for (k in PROPS) n.attrs[k]?.let { out[k] = it }
            for ((sel, decls) in rules) if (SvgCss.matches(sel, n)) out.putAll(decls)
            n.attrs["style"]?.let { out.putAll(SvgCss.declarations(it)) }
            return out
        }

        private fun styleOf(p: Map<String, String>, s: Style) = Style(
            fill = p["fill"]?.takeIf { it != "inherit" } ?: s.fill,
            fillOpacity = p["fill-opacity"]?.let(::fraction) ?: s.fillOpacity,
            fillRule = p["fill-rule"] ?: s.fillRule,
            stroke = p["stroke"]?.takeIf { it != "inherit" } ?: s.stroke,
            strokeOpacity = p["stroke-opacity"]?.let(::fraction) ?: s.strokeOpacity,
            strokeWidth = p["stroke-width"]?.removeSuffix("px")?.toFloatOrNull() ?: s.strokeWidth,
            cap = p["stroke-linecap"] ?: s.cap,
            join = p["stroke-linejoin"] ?: s.join,
            // Not inherited in SVG, but a group's opacity reaches everything in it: close enough for an icon.
            opacity = s.opacity * (p["opacity"]?.let(::fraction) ?: 1f),
        )

        private fun shape(n: SvgNode): Path? {
            val a = n.attrs
            val path = Path()
            when (n.name) {
                "path" -> {
                    val steps = SvgPath.parse(a["d"] ?: return null)
                    if (steps.isEmpty()) return null
                    for (s in steps) when (s) {
                        is PathStep.Move -> path.moveTo(s.x, s.y)
                        is PathStep.Line -> path.lineTo(s.x, s.y)
                        is PathStep.Quad -> path.quadTo(s.x1, s.y1, s.x, s.y)
                        is PathStep.Cubic -> path.cubicTo(s.x1, s.y1, s.x2, s.y2, s.x, s.y)
                        PathStep.Close -> path.close()
                    }
                }
                "rect" -> {
                    val x = num(a["x"]); val y = num(a["y"]); val w = num(a["width"]); val h = num(a["height"])
                    if (w <= 0 || h <= 0) return null
                    var rx = a["rx"]?.let(::num); var ry = a["ry"]?.let(::num)
                    if (rx == null) rx = ry ?: 0f
                    if (ry == null) ry = rx
                    path.addRoundRect(x, y, x + w, y + h, minOf(rx, w / 2), minOf(ry, h / 2), Path.Direction.CW)
                }
                "circle" -> {
                    val r = num(a["r"]); if (r <= 0) return null
                    path.addCircle(num(a["cx"]), num(a["cy"]), r, Path.Direction.CW)
                }
                "ellipse" -> {
                    val cx = num(a["cx"]); val cy = num(a["cy"]); val rx = num(a["rx"]); val ry = num(a["ry"])
                    if (rx <= 0 || ry <= 0) return null
                    path.addOval(cx - rx, cy - ry, cx + rx, cy + ry, Path.Direction.CW)
                }
                "line" -> {
                    path.moveTo(num(a["x1"]), num(a["y1"]))
                    path.lineTo(num(a["x2"]), num(a["y2"]))
                }
                "polyline", "polygon" -> {
                    val v = Numbers(a["points"].orEmpty()).all()
                    if (v.size < 4) return null
                    path.moveTo(v[0], v[1])
                    var i = 2
                    while (i + 1 < v.size) { path.lineTo(v[i], v[i + 1]); i += 2 }
                    if (n.name == "polygon") path.close()
                }
                else -> return null
            }
            return path
        }

        private fun paint(path: Path, n: SvgNode, m: Affine, s: Style) {
            path.fillType = if (s.fillRule == "evenodd") Path.FillType.EVEN_ODD else Path.FillType.WINDING
            val bounds = android.graphics.RectF().also { path.computeBounds(it, true) }
            path.transform(matrix(m))
            val scale = kotlin.math.sqrt(kotlin.math.abs(m.a * m.d - m.b * m.c))
            ink(s.fill, s.fillOpacity * s.opacity, bounds, m)?.let { p ->
                p.style = Paint.Style.FILL
                canvas.drawPath(path, p)
                drew = true
            }
            ink(s.stroke, s.strokeOpacity * s.opacity, bounds, m)?.let { p ->
                p.style = Paint.Style.STROKE
                p.strokeWidth = s.strokeWidth * scale
                p.strokeCap = when (s.cap) { "round" -> Paint.Cap.ROUND; "square" -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
                p.strokeJoin = when (s.join) { "round" -> Paint.Join.ROUND; "bevel" -> Paint.Join.BEVEL; else -> Paint.Join.MITER }
                canvas.drawPath(path, p)
                drew = true
            }
        }

        /** A colour or a gradient by `url(#id)`; null for none. [box]: the shape's bounds before its transform. */
        private fun ink(value: String, alpha: Float, box: android.graphics.RectF, m: Affine): Paint? {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val ref = Regex("url\\(\\s*['\"]?#([^)'\"]+)['\"]?\\s*\\)").find(value)?.groupValues?.get(1)
            if (ref != null) {
                val shader = gradient(ref, box, m)
                if (shader == null) {
                    // A fallback after the url, as in `url(#g) red`.
                    return ink(value.substringAfter(')').trim().ifEmpty { "none" }, alpha, box, m)
                }
                paint.shader = shader
                paint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
                return paint
            }
            val argb = SvgColor.parse(value) ?: return null
            val a = ((argb ushr 24) and 0xFF) * alpha
            if (a <= 0f) return null
            paint.color = ((a.toInt().coerceIn(0, 255).toLong() shl 24) or (argb and 0xFFFFFF)).toInt()
            return paint
        }

        private fun gradient(id: String, box: android.graphics.RectF, m: Affine): Shader? {
            val g = ids[id] ?: return null
            if (g.name != "linearGradient" && g.name != "radialGradient") return null
            // Stops and attributes may come from the gradient it refers to.
            val chain = ArrayList<SvgNode>()
            var cur: SvgNode? = g
            while (cur != null && chain.size < 8) {
                chain += cur
                cur = (cur.attrs["href"] ?: cur.attrs["xlink:href"])?.removePrefix("#")?.let(ids::get)
            }
            fun attr(name: String): String? = chain.firstNotNullOfOrNull { it.attrs[name] }
            val stopsOf = chain.firstOrNull { c -> c.children.any { it.name == "stop" } }?.children?.filter { it.name == "stop" }.orEmpty()
            if (stopsOf.isEmpty()) return null
            val colors = IntArray(stopsOf.size)
            val offsets = FloatArray(stopsOf.size)
            var last = 0f
            stopsOf.forEachIndexed { i, stop ->
                val p = HashMap<String, String>()
                stop.attrs["stop-color"]?.let { p["stop-color"] = it }
                stop.attrs["stop-opacity"]?.let { p["stop-opacity"] = it }
                stop.attrs["style"]?.let { p.putAll(SvgCss.declarations(it)) }
                for ((sel, decls) in rules) if (SvgCss.matches(sel, stop)) p.putAll(decls)
                val argb = SvgColor.parse(p["stop-color"] ?: "black") ?: 0L
                val a = ((argb ushr 24) and 0xFF) * (p["stop-opacity"]?.let(::fraction) ?: 1f)
                colors[i] = ((a.toInt().toLong() shl 24) or (argb and 0xFFFFFF)).toInt()
                last = maxOf(last, stop.attrs["offset"]?.let(::fraction) ?: 0f)
                offsets[i] = last
            }
            val user = attr("gradientUnits") == "userSpaceOnUse"
            fun coord(name: String, def: Float) = attr(name)?.let { v -> if (v.endsWith('%')) v.dropLast(1).toFloat() / 100 else v.toFloatOrNull() } ?: def
            val shader = if (g.name == "linearGradient") LinearGradient(coord("x1", 0f), coord("y1", 0f), coord("x2", 1f), coord("y2", 0f), colors, offsets, Shader.TileMode.CLAMP)
            else {
                val r = coord("r", 0.5f)
                if (r <= 0) return null
                RadialGradient(coord("cx", 0.5f), coord("cy", 0.5f), r, colors, offsets, Shader.TileMode.CLAMP)
            }
            // Into the canvas: the shape's own box for bounding-box units, then the gradient's transform, then the shape's.
            var local = Affine.parse(attr("gradientTransform"))
            if (!user) local = Affine(box.width(), 0f, 0f, box.height(), box.left, box.top) * local
            shader.setLocalMatrix(matrix(m * local))
            return shader
        }

        private fun matrix(a: Affine) = Matrix().apply { setValues(floatArrayOf(a.a, a.c, a.e, a.b, a.d, a.f, 0f, 0f, 1f)) }

        private fun num(v: String?): Float = v?.trim()?.removeSuffix("px")?.toFloatOrNull() ?: 0f

        private fun fraction(v: String): Float? = v.trim().let { if (it.endsWith('%')) it.dropLast(1).toFloatOrNull()?.div(100) else it.toFloatOrNull() }?.coerceIn(0f, 1f)
    }

    private const val MAX_DEPTH = 32
    private val PROPS = listOf(
        "fill", "fill-opacity", "fill-rule", "stroke", "stroke-opacity", "stroke-width", "stroke-linecap", "stroke-linejoin",
        "opacity", "display", "visibility",
    )
}
