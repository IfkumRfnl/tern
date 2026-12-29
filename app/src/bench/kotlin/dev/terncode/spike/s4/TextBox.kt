package dev.terncode.spike.s4

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RecordingCanvas
import android.graphics.RenderNode
import android.text.Layout

/** How one kind of block is drawn. */
internal enum class Mode {
    /** Compose text. */
    COMPOSE,
    /** `StaticLayout` over `PrecomputedText`, drawn on the main thread (the plan's first idea). */
    PRECOMPUTED,
    /** `StaticLayout` over a plain spannable, drawn on the main thread. */
    LAYOUT,
    /** Code only: coloured runs drawn one by one on the main thread, no `Layout` at all. Prose uses [LAYOUT]. */
    RUNS,
    /** As [RUNS], but the drawing commands are recorded off the main thread; the main thread replays one node. */
    RECORDED,
}

/**
 * The finished drawing of one block. Built off the main thread.
 *
 * [node] holds the recorded commands. The system throws a node's commands away once it leaves the screen, so a node
 * is used for one appearance: [BoxWindow] drops it when the block leaves the viewport and records a new one.
 */
internal abstract class TextBox(val height: Int, private val width: Int) {
    @Volatile var node: RenderNode? = null

    /** Draws at 0, 0. */
    protected abstract fun paint(c: Canvas)

    fun record() {
        if (node != null) return
        val n = RenderNode("s4")
        n.setPosition(0, 0, width, height)
        n.setClipToBounds(false)
        val c = n.beginRecording(width, height)
        try {
            paint(c)
        } finally {
            n.endRecording()
        }
        node = n
    }

    /** Main thread. Returns false when the commands had to be issued here although a recording was expected. */
    fun draw(c: Canvas, dx: Float, dy: Float): Boolean {
        val n = node
        c.translate(dx, dy)
        val recorded = n != null && c is RecordingCanvas && n.hasDisplayList()
        if (recorded) c.drawRenderNode(n) else paint(c)
        c.translate(-dx, -dy)
        return recorded
    }
}

/** Platform layouts at fixed positions. */
internal class LayoutBox(height: Int, width: Int, private val parts: Array<Layout>, private val xy: IntArray) :
    TextBox(height, width) {
    override fun paint(c: Canvas) {
        for (i in parts.indices) {
            val x = xy[i * 2].toFloat()
            val y = xy[i * 2 + 1].toFloat()
            c.translate(x, y)
            parts[i].draw(c)
            c.translate(-x, -y)
        }
    }
}

/** The paints of one thread: a run may be recorded on the text thread while the main thread draws another. */
internal class Pens(val byKind: Array<Paint>, val advance: Float, val lineHeight: Int, val baseline: Float)

/**
 * Monospaced code without any `Layout`: one `drawTextRun` per coloured run, x from the column. Only for text in which
 * every character is one cell wide ([fits]); anything else goes through [LayoutBox].
 */
internal class RunsBox(
    private val code: RichText,
    lines: Int,
    width: Int,
    private val left: Int,
    lineHeight: Int,
    private val pens: ThreadLocal<Pens>,
) : TextBox(lines * lineHeight, width) {

    override fun paint(c: Canvas) {
        val p = pens.get()!!
        val text = code.text
        var buf = CharArray(160)
        var at = 0
        var line = 0
        var span = 0
        while (at <= text.length) {
            val eol = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            val n = eol - at
            if (n > buf.size) buf = CharArray(n * 2)
            if (n > 0) {
                text.toCharArray(buf, 0, at, eol)
                span = line(c, p, buf, at, n, line * p.lineHeight + p.baseline, span)
            }
            at = eol + 1
            line++
        }
    }

    /** Draws one line; returns the first span that may still matter for the next line. */
    private fun line(c: Canvas, p: Pens, buf: CharArray, start: Int, n: Int, y: Float, from: Int): Int {
        val spans = code.spans
        var s = from
        var i = 0
        while (i < n) {
            while (s < spans.size && spans[s + 1] <= start + i) s += 3
            val next = if (s < spans.size) spans[s] - start else n
            if (next > i) {
                run(c, p, buf, i, minOf(next, n), y, PLAIN)
                i = minOf(next, n)
            } else {
                val end = minOf(spans[s + 1] - start, n)
                run(c, p, buf, i, end, y, spans[s + 2])
                i = end
            }
        }
        return s
    }

    private fun run(c: Canvas, p: Pens, buf: CharArray, from: Int, to: Int, y: Float, kind: Int) {
        var a = from
        var b = to
        while (a < b && buf[a] == ' ') a++
        while (b > a && buf[b - 1] == ' ') b--
        if (a == b) return
        c.drawTextRun(buf, a, b - a, a, b - a, left + a * p.advance, y, false, p.byKind[kind])
    }

    companion object {
        /** Index of the pen for text without a colour. */
        const val PLAIN = Span.COUNT

        /** True when column times advance is the right position for every character. */
        fun fits(text: String): Boolean {
            for (ch in text) if (ch != '\n' && (ch < ' ' || ch > '~')) return false
            return true
        }
    }
}
