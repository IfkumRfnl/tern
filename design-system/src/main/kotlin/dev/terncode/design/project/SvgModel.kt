package dev.terncode.design.project

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * The part of SVG that favicons use, read without a library: elements, attributes, a `<style>` of simple rules, path data,
 * transforms and colours. Pure, so it is tested without a phone; [SvgPicture] draws it.
 */
internal class SvgNode(val name: String, val attrs: Map<String, String>, val children: List<SvgNode>, val text: String)

internal object SvgXml {
    /** Null for what is no SVG. Comments, declarations and processing instructions are skipped; entities of XML are read. */
    fun parse(s: String): SvgNode? {
        val stack = ArrayList<Triple<String, Map<String, String>, ArrayList<SvgNode>>>()
        val texts = ArrayList<StringBuilder>()
        var root: SvgNode? = null
        var i = 0
        while (i < s.length) {
            val lt = s.indexOf('<', i).let { if (it < 0) s.length else it }
            if (lt > i && texts.isNotEmpty()) texts.last().append(entities(s.substring(i, lt)))
            if (lt == s.length) break
            when {
                s.startsWith("<!--", lt) -> i = s.indexOf("-->", lt).let { if (it < 0) s.length else it + 3 }
                s.startsWith("<![CDATA[", lt) -> {
                    val end = s.indexOf("]]>", lt).let { if (it < 0) s.length else it }
                    if (texts.isNotEmpty()) texts.last().append(s, lt + 9, end)
                    i = minOf(s.length, end + 3)
                }
                s.startsWith("<?", lt) || s.startsWith("<!", lt) -> i = skipDeclaration(s, lt)
                s.startsWith("</", lt) -> {
                    val gt = s.indexOf('>', lt).let { if (it < 0) s.length else it }
                    val open = stack.removeLastOrNull() ?: return root
                    val node = SvgNode(open.first, open.second, open.third, texts.removeAt(texts.lastIndex).toString())
                    if (stack.isEmpty()) root = node else stack.last().third += node
                    i = gt + 1
                }
                else -> {
                    var j = lt + 1
                    while (j < s.length && !s[j].isWhitespace() && s[j] != '>' && s[j] != '/') j++
                    val name = local(s.substring(lt + 1, j))
                    val attrs = LinkedHashMap<String, String>()
                    while (j < s.length) {
                        while (j < s.length && s[j].isWhitespace()) j++
                        if (j >= s.length || s[j] == '>' || s[j] == '/') break
                        val k0 = j
                        while (j < s.length && s[j] != '=' && !s[j].isWhitespace() && s[j] != '>' && s[j] != '/') j++
                        val key = s.substring(k0, j)
                        while (j < s.length && s[j].isWhitespace()) j++
                        if (j < s.length && s[j] == '=') {
                            j++
                            while (j < s.length && s[j].isWhitespace()) j++
                            val q = s.getOrNull(j)
                            if (q == '"' || q == '\'') {
                                val end = s.indexOf(q, j + 1).let { if (it < 0) s.length else it }
                                attrs[key] = entities(s.substring(j + 1, end))
                                j = end + 1
                            } else {
                                val v0 = j
                                while (j < s.length && !s[j].isWhitespace() && s[j] != '>') j++
                                attrs[key] = s.substring(v0, j)
                            }
                        } else attrs[key] = ""
                    }
                    val selfClosing = j < s.length && s[j] == '/'
                    val gt = s.indexOf('>', j).let { if (it < 0) s.length else it }
                    if (selfClosing) {
                        val node = SvgNode(name, attrs, emptyList(), "")
                        if (stack.isEmpty()) root = root ?: node else stack.last().third += node
                    } else {
                        stack += Triple(name, attrs, ArrayList())
                        texts += StringBuilder()
                    }
                    i = gt + 1
                }
            }
        }
        // What is left open closes at the end.
        while (stack.isNotEmpty()) {
            val open = stack.removeAt(stack.lastIndex)
            val node = SvgNode(open.first, open.second, open.third, texts.removeAt(texts.lastIndex).toString())
            if (stack.isEmpty()) root = node else stack.last().third += node
        }
        return root?.takeIf { it.name == "svg" }
    }

    private fun skipDeclaration(s: String, at: Int): Int {
        // A DOCTYPE may hold an internal subset in brackets.
        var depth = 0
        var i = at + 2
        while (i < s.length) {
            when (s[i]) {
                '[' -> depth++
                ']' -> depth--
                '>' -> if (depth <= 0) return i + 1
            }
            i++
        }
        return s.length
    }

    private fun local(name: String) = name.substringAfter(':')

    private fun entities(t: String): String = if ('&' !in t) t else t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}

/** One step of a path, absolute, with arcs already turned into curves. */
internal sealed interface PathStep {
    data class Move(val x: Float, val y: Float) : PathStep
    data class Line(val x: Float, val y: Float) : PathStep
    data class Quad(val x1: Float, val y1: Float, val x: Float, val y: Float) : PathStep
    data class Cubic(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val x: Float, val y: Float) : PathStep
    data object Close : PathStep
}

internal object SvgPath {
    /** As SVG's path grammar reads it, forgiving at the end: what was read before an error is drawn. */
    fun parse(d: String): List<PathStep> {
        val out = ArrayList<PathStep>()
        val n = Numbers(d)
        var cmd = ' '
        var x = 0f; var y = 0f
        var sx = 0f; var sy = 0f
        var cx = 0f; var cy = 0f // last control point
        var last = ' '
        while (true) {
            n.skip()
            if (n.atEnd) break
            val c = n.peek()
            if (c.isLetter()) {
                cmd = c
                n.advance()
            } else if (cmd == ' ') break
            val rel = cmd.isLowerCase()
            val ox = if (rel) x else 0f
            val oy = if (rel) y else 0f
            try {
                when (cmd.uppercaseChar()) {
                    'M' -> {
                        x = ox + n.next(); y = oy + n.next()
                        sx = x; sy = y
                        out += PathStep.Move(x, y)
                        // Pairs after a move are lines.
                        cmd = if (rel) 'l' else 'L'
                    }
                    'L' -> { x = ox + n.next(); y = oy + n.next(); out += PathStep.Line(x, y) }
                    'H' -> { x = ox + n.next(); out += PathStep.Line(x, y) }
                    'V' -> { y = oy + n.next(); out += PathStep.Line(x, y) }
                    'C' -> {
                        val x1 = ox + n.next(); val y1 = oy + n.next(); val x2 = ox + n.next(); val y2 = oy + n.next()
                        x = ox + n.next(); y = oy + n.next()
                        out += PathStep.Cubic(x1, y1, x2, y2, x, y); cx = x2; cy = y2
                    }
                    'S' -> {
                        val x1 = if (last.uppercaseChar() == 'C' || last.uppercaseChar() == 'S') 2 * x - cx else x
                        val y1 = if (last.uppercaseChar() == 'C' || last.uppercaseChar() == 'S') 2 * y - cy else y
                        val x2 = ox + n.next(); val y2 = oy + n.next()
                        x = ox + n.next(); y = oy + n.next()
                        out += PathStep.Cubic(x1, y1, x2, y2, x, y); cx = x2; cy = y2
                    }
                    'Q' -> {
                        val x1 = ox + n.next(); val y1 = oy + n.next()
                        x = ox + n.next(); y = oy + n.next()
                        out += PathStep.Quad(x1, y1, x, y); cx = x1; cy = y1
                    }
                    'T' -> {
                        val x1 = if (last.uppercaseChar() == 'Q' || last.uppercaseChar() == 'T') 2 * x - cx else x
                        val y1 = if (last.uppercaseChar() == 'Q' || last.uppercaseChar() == 'T') 2 * y - cy else y
                        x = ox + n.next(); y = oy + n.next()
                        out += PathStep.Quad(x1, y1, x, y); cx = x1; cy = y1
                    }
                    'A' -> {
                        val rx = n.next(); val ry = n.next(); val rot = n.next()
                        val large = n.flag(); val sweep = n.flag()
                        val x2 = ox + n.next(); val y2 = oy + n.next()
                        arc(out, x, y, rx, ry, rot, large, sweep, x2, y2)
                        x = x2; y = y2
                    }
                    'Z' -> {
                        out += PathStep.Close
                        x = sx; y = sy
                    }
                    else -> return out
                }
            } catch (_: NumberFormatException) {
                return out
            }
            last = cmd
            if (cmd.uppercaseChar() == 'Z') cmd = ' '
        }
        return out
    }

    /** SVG's endpoint arc (implementation notes F.6) as cubic curves of at most 90 degrees each. */
    private fun arc(out: MutableList<PathStep>, x1: Float, y1: Float, rx0: Float, ry0: Float, angle: Float, large: Boolean, sweep: Boolean, x2: Float, y2: Float) {
        if (x1 == x2 && y1 == y2) return
        var rx = abs(rx0).toDouble()
        var ry = abs(ry0).toDouble()
        if (rx == 0.0 || ry == 0.0) {
            out += PathStep.Line(x2, y2)
            return
        }
        val phi = Math.toRadians(angle.toDouble())
        val cosPhi = cos(phi)
        val sinPhi = sin(phi)
        val dx = (x1 - x2) / 2.0
        val dy = (y1 - y2) / 2.0
        val x1p = cosPhi * dx + sinPhi * dy
        val y1p = -sinPhi * dx + cosPhi * dy
        val lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry)
        if (lambda > 1) {
            rx *= sqrt(lambda)
            ry *= sqrt(lambda)
        }
        val num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
        val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
        var coef = sqrt(maxOf(0.0, num / den))
        if (large == sweep) coef = -coef
        val cxp = coef * rx * y1p / ry
        val cyp = -coef * ry * x1p / rx
        val cx = cosPhi * cxp - sinPhi * cyp + (x1 + x2) / 2.0
        val cy = sinPhi * cxp + cosPhi * cyp + (y1 + y2) / 2.0
        val theta1 = angleOf(1.0, 0.0, (x1p - cxp) / rx, (y1p - cyp) / ry)
        var delta = angleOf((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
        if (!sweep && delta > 0) delta -= 2 * PI
        if (sweep && delta < 0) delta += 2 * PI
        val segments = ceil(abs(delta) / (PI / 2)).toInt().coerceAtLeast(1)
        val step = delta / segments
        val k = 4.0 / 3.0 * tan(step / 4)
        var t = theta1
        for (s in 0 until segments) {
            val c1 = cos(t); val s1 = sin(t)
            val c2 = cos(t + step); val s2 = sin(t + step)
            fun px(c: Double, si: Double) = (cx + rx * c * cosPhi - ry * si * sinPhi).toFloat()
            fun py(c: Double, si: Double) = (cy + rx * c * sinPhi + ry * si * cosPhi).toFloat()
            val q1x = c1 - k * s1; val q1y = s1 + k * c1
            val q2x = c2 + k * s2; val q2y = s2 - k * c2
            out += PathStep.Cubic(px(q1x, q1y), py(q1x, q1y), px(q2x, q2y), py(q2x, q2y), px(c2, s2), py(c2, s2))
            t += step
        }
    }

    private fun angleOf(ux: Double, uy: Double, vx: Double, vy: Double): Double = atan2(ux * vy - uy * vx, ux * vx + uy * vy)
}

/** Numbers as SVG writes them: `1.5.5` is two, `-1-2` is two, and an arc's flags may stand without a gap. */
internal class Numbers(private val s: String) {
    private var i = 0
    val atEnd: Boolean get() = i >= s.length

    fun peek(): Char = s[i]

    fun advance() {
        i++
    }

    fun skip() {
        while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++
    }

    fun flag(): Boolean {
        skip()
        if (i >= s.length || (s[i] != '0' && s[i] != '1')) throw NumberFormatException("flag")
        return s[i++] == '1'
    }

    fun next(): Float {
        skip()
        val start = i
        if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
        var dot = false
        while (i < s.length) {
            val c = s[i]
            if (c.isDigit()) i++
            else if (c == '.' && !dot) { dot = true; i++ }
            else if ((c == 'e' || c == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || s[i + 1] == '-' || s[i + 1] == '+')) {
                i += 2
                while (i < s.length && s[i].isDigit()) i++
                break
            } else break
        }
        if (i == start) throw NumberFormatException("at $i")
        return s.substring(start, i).toFloat()
    }

    /** All that are there, for lists like a polygon's points or a viewBox. */
    fun all(): List<Float> {
        val out = ArrayList<Float>()
        while (true) {
            skip()
            if (atEnd) return out
            try { out += next() } catch (_: NumberFormatException) { return out }
        }
    }
}

/** A 2D affine transform, as SVG's `matrix(a b c d e f)`. */
internal data class Affine(val a: Float = 1f, val b: Float = 0f, val c: Float = 0f, val d: Float = 1f, val e: Float = 0f, val f: Float = 0f) {
    operator fun times(o: Affine) = Affine(
        a * o.a + c * o.b, b * o.a + d * o.b,
        a * o.c + c * o.d, b * o.c + d * o.d,
        a * o.e + c * o.f + e, b * o.e + d * o.f + f,
    )

    companion object {
        val I = Affine()

        fun parse(t: String?): Affine {
            if (t.isNullOrBlank()) return I
            var m = I
            val re = Regex("([a-zA-Z]+)\\s*\\(([^)]*)\\)")
            for (match in re.findAll(t)) {
                val v = Numbers(match.groupValues[2]).all()
                fun at(k: Int, def: Float = 0f) = v.getOrElse(k) { def }
                val next = when (match.groupValues[1]) {
                    "matrix" -> if (v.size >= 6) Affine(v[0], v[1], v[2], v[3], v[4], v[5]) else I
                    "translate" -> Affine(e = at(0), f = at(1))
                    "scale" -> Affine(a = at(0, 1f), d = if (v.size > 1) v[1] else at(0, 1f))
                    "rotate" -> {
                        val r = Math.toRadians(at(0).toDouble())
                        val rot = Affine(cos(r).toFloat(), sin(r).toFloat(), -sin(r).toFloat(), cos(r).toFloat())
                        if (v.size >= 3) Affine(e = v[1], f = v[2]) * rot * Affine(e = -v[1], f = -v[2]) else rot
                    }
                    "skewX" -> Affine(c = tan(Math.toRadians(at(0).toDouble())).toFloat())
                    "skewY" -> Affine(b = tan(Math.toRadians(at(0).toDouble())).toFloat())
                    else -> I
                }
                m *= next
            }
            return m
        }
    }
}

internal object SvgColor {
    /** ARGB, or null for `none`; `currentColor` is black, as a favicon has no text colour around it. */
    fun parse(v: String?): Long? {
        val s = v?.trim()?.lowercase() ?: return null
        if (s.isEmpty() || s == "none" || s == "transparent") return null
        if (s == "currentcolor") return 0xFF000000
        if (s.startsWith("#")) {
            val h = s.substring(1)
            val full = when (h.length) {
                3 -> "ff" + h.map { "$it$it" }.joinToString("")
                4 -> h.substring(3).let { "$it$it" } + h.substring(0, 3).map { "$it$it" }.joinToString("")
                6 -> "ff$h"
                8 -> h.substring(6) + h.substring(0, 6)
                else -> return null
            }
            return full.toLongOrNull(16)
        }
        if (s.startsWith("rgb")) {
            val parts = s.substringAfter('(').substringBefore(')').split(',', ' ', '/').filter { it.isNotBlank() }
            if (parts.size < 3) return null
            fun channel(p: String) = (if (p.endsWith('%')) p.dropLast(1).toFloat() * 2.55f else p.toFloat()).toInt().coerceIn(0, 255).toLong()
            val alpha = parts.getOrNull(3)?.let { (if (it.endsWith('%')) it.dropLast(1).toFloat() / 100 else it.toFloat()).coerceIn(0f, 1f) } ?: 1f
            return runCatching { ((alpha * 255).toLong() shl 24) or (channel(parts[0]) shl 16) or (channel(parts[1]) shl 8) or channel(parts[2]) }.getOrNull()
        }
        return NAMED[s]
    }

    private val NAMED = mapOf(
        "black" to 0xFF000000, "white" to 0xFFFFFFFF, "red" to 0xFFFF0000, "green" to 0xFF008000, "blue" to 0xFF0000FF,
        "yellow" to 0xFFFFFF00, "orange" to 0xFFFFA500, "purple" to 0xFF800080, "gray" to 0xFF808080, "grey" to 0xFF808080,
        "silver" to 0xFFC0C0C0, "navy" to 0xFF000080, "teal" to 0xFF008080, "maroon" to 0xFF800000, "lime" to 0xFF00FF00,
        "aqua" to 0xFF00FFFF, "cyan" to 0xFF00FFFF, "fuchsia" to 0xFFFF00FF, "magenta" to 0xFFFF00FF, "olive" to 0xFF808000,
        "pink" to 0xFFFFC0CB, "gold" to 0xFFFFD700, "indigo" to 0xFF4B0082, "violet" to 0xFFEE82EE, "brown" to 0xFFA52A2A,
        "darkgray" to 0xFFA9A9A9, "lightgray" to 0xFFD3D3D3, "whitesmoke" to 0xFFF5F5F5, "tomato" to 0xFFFF6347,
    )
}

/** `<style>` rules of the simplest kind: `.class`, `#id` and element names, comma lists; at-rules are left out. */
internal object SvgCss {
    fun parse(css: String): List<Pair<String, Map<String, String>>> {
        val out = ArrayList<Pair<String, Map<String, String>>>()
        val clean = css.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        var i = 0
        while (i < clean.length) {
            val open = clean.indexOf('{', i)
            if (open < 0) break
            val selectors = clean.substring(i, open).trim()
            if (selectors.startsWith("@")) {
                // An at-rule's block is skipped whole: media queries choose for a screen we do not know.
                var depth = 0
                var j = open
                while (j < clean.length) {
                    if (clean[j] == '{') depth++ else if (clean[j] == '}') { depth--; if (depth == 0) break }
                    j++
                }
                i = j + 1
                continue
            }
            val close = clean.indexOf('}', open).let { if (it < 0) clean.length else it }
            val decls = declarations(clean.substring(open + 1, close))
            for (sel in selectors.split(',')) sel.trim().takeIf { it.isNotEmpty() }?.let { out += it to decls }
            i = close + 1
        }
        return out
    }

    fun declarations(style: String): Map<String, String> = style.split(';').mapNotNull { d ->
        val k = d.substringBefore(':', "").trim().lowercase()
        val v = d.substringAfter(':', "").replace("!important", "").trim()
        if (k.isEmpty() || v.isEmpty()) null else k to v
    }.toMap()

    fun matches(selector: String, node: SvgNode): Boolean = when {
        selector.startsWith(".") -> selector.drop(1) in node.attrs["class"].orEmpty().split(' ', '\t', '\n')
        selector.startsWith("#") -> node.attrs["id"] == selector.drop(1)
        else -> selector == node.name || (selector.contains('.') && selector.substringBefore('.') == node.name && selector.substringAfter('.') in node.attrs["class"].orEmpty().split(' '))
    }
}
