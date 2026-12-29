package dev.terncode.feature.terminal

import android.graphics.Canvas
import android.graphics.Paint

/** Lines and blocks are drawn, not written: so they meet whatever the font. */
internal object Boxes {
    /**
     * How the four arms of a character look, up, right, down, left: 0 none, 1 thin, 2 thick, 3 double.
     * From U+2500; the dashed ones are drawn whole. The diagonals are left to the font.
     */
    private const val ARMS =
        "0101 0202 1010 2020 0101 0202 1010 2020 0101 0202 1010 2020 0110 0210 0120 0220 " +
            "0011 0012 0021 0022 1100 1200 2100 2200 1001 1002 2001 2002 1110 1210 2110 1120 " +
            "2120 2210 1220 2220 1011 1012 2011 1021 2021 2012 1022 2022 0111 0112 0211 0212 " +
            "0121 0122 0221 0222 1101 1102 1201 1202 2101 2102 2201 2202 1111 1112 1211 1212 " +
            "2111 1121 2121 2112 2211 1122 1221 2212 1222 2122 2221 2222 0101 0202 1010 2020 " +
            "0303 3030 0310 0130 0330 0013 0031 0033 1300 3100 3300 1003 3001 3003 1310 3130 " +
            "3330 1013 3031 3033 0313 0131 0333 1303 3101 3303 1313 3131 3333 0110 0011 1001 " +
            "1100 ---- ---- ---- 0001 1000 0100 0010 0002 2000 0200 0020 0201 1020 0102 2010 "

    /** False for what is not drawn here. */
    fun draw(canvas: Canvas, paint: Paint, c: Int, x: Float, y: Float, w: Float, h: Float, color: Int): Boolean {
        if (c !in 0x2500..0x259F) return false
        paint.color = color
        return if (c < 0x2580) line(canvas, paint, c - 0x2500, x, y, w, h) else block(canvas, paint, c, x, y, w, h, color)
    }

    private fun line(canvas: Canvas, paint: Paint, i: Int, x: Float, y: Float, w: Float, h: Float): Boolean {
        val at = i * 5
        if (ARMS[at] == '-') return false
        val thin = maxOf(1f, h / 18f)
        val cx = x + w / 2
        val cy = y + h / 2
        for (arm in 0..3) {
            val kind = ARMS[at + arm] - '0'
            if (kind == 0) continue
            val half = (if (kind == 2) thin * 2 else thin) / 2
            val gaps = if (kind == 3) floatArrayOf(-thin * 1.5f, thin * 1.5f) else floatArrayOf(0f)
            for (gap in gaps) when (arm) {
                0 -> canvas.drawRect(cx + gap - half, y, cx + gap + half, cy + half + (if (kind == 3) thin else 0f), paint)
                1 -> canvas.drawRect(cx - half - (if (kind == 3) thin else 0f), cy + gap - half, x + w, cy + gap + half, paint)
                2 -> canvas.drawRect(cx + gap - half, cy - half - (if (kind == 3) thin else 0f), cx + gap + half, y + h, paint)
                else -> canvas.drawRect(x, cy + gap - half, cx + half + (if (kind == 3) thin else 0f), cy + gap + half, paint)
            }
        }
        return true
    }

    private fun block(canvas: Canvas, paint: Paint, c: Int, x: Float, y: Float, w: Float, h: Float, color: Int): Boolean {
        fun rect(l: Float, t: Float, r: Float, b: Float) = canvas.drawRect(x + w * l, y + h * t, x + w * r, y + h * b, paint)
        when (c) {
            0x2580 -> rect(0f, 0f, 1f, 0.5f)
            in 0x2581..0x2588 -> rect(0f, 1f - (c - 0x2580) / 8f, 1f, 1f)
            in 0x2589..0x258F -> rect(0f, 0f, (0x2590 - c) / 8f, 1f)
            0x2590 -> rect(0.5f, 0f, 1f, 1f)
            in 0x2591..0x2593 -> {
                paint.color = (color and 0xFFFFFF) or ((c - 0x2590) * 64 shl 24)
                rect(0f, 0f, 1f, 1f)
                paint.color = color
            }
            0x2594 -> rect(0f, 0f, 1f, 1 / 8f)
            0x2595 -> rect(7 / 8f, 0f, 1f, 1f)
            else -> {
                // Quarters: upper left 1, upper right 2, lower left 4, lower right 8.
                val q = QUARTERS[c - 0x2596]
                if (q and 1 != 0) rect(0f, 0f, 0.5f, 0.5f)
                if (q and 2 != 0) rect(0.5f, 0f, 1f, 0.5f)
                if (q and 4 != 0) rect(0f, 0.5f, 0.5f, 1f)
                if (q and 8 != 0) rect(0.5f, 0.5f, 1f, 1f)
            }
        }
        return true
    }

    private val QUARTERS = intArrayOf(4, 8, 1, 13, 9, 7, 11, 2, 6, 14)
}
