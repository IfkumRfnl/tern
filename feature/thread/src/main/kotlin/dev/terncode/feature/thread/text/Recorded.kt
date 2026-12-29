package dev.terncode.feature.thread.text

import android.graphics.Canvas
import android.graphics.RecordingCanvas
import android.graphics.RenderNode
import android.text.Layout

/**
 * A finished drawing. Its commands are recorded off the main thread, which only replays them (docs/decisions/005).
 *
 * The system throws a node's commands away once it leaves the screen, so a recording is good for one appearance: it is
 * forgotten when the block leaves the viewport and made anew before the block can come back.
 */
internal abstract class Recorded(val width: Int, val height: Int) {
    @Volatile
    private var node: RenderNode? = null
    val isRecorded: Boolean get() = node != null

    /** Draws at 0, 0. Any thread, one at a time. */
    protected abstract fun paint(c: Canvas)

    /** Text thread. */
    fun record() {
        if (node != null || width <= 0 || height <= 0) return
        val n = RenderNode("tern")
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

    fun forget() {
        node = null
    }

    /** Main thread. False when the commands had to be issued here. */
    fun draw(c: Canvas, x: Float, y: Float): Boolean {
        if (width <= 0 || height <= 0) return true
        val n = node
        val isThere = n != null && n.hasDisplayList()
        // Thrown away by the system though the block has not left: without this it would never be recorded again.
        if (n != null && !isThere) node = null
        val replays = isThere && c is RecordingCanvas
        c.translate(x, y)
        if (replays) c.drawRenderNode(n) else paint(c)
        c.translate(-x, -y)
        return replays
    }
}

/** Texts at fixed places, over [under]. */
internal class TextPlate(width: Int, height: Int, private val look: Look, private val parts: List<Placed>, private val under: Under? = null) :
    Recorded(width, height) {
    class Placed(val words: Words, val x: Float, val y: Float)

    /** The text itself, where there is one. */
    val main: Placed get() = parts[0]

    fun interface Under {
        fun draw(c: Canvas, pens: Pens)
    }

    override fun paint(c: Canvas) {
        val pens = look.pens.get()!!
        under?.draw(c, pens)
        for (p in parts) p.words.draw(c, p.x, p.y)
    }

    fun targetAt(x: Float, y: Float) = parts.firstNotNullOfOrNull { it.words.targetAt(x - it.x, y - it.y) }
}

/** Lines that are one layout each: labels. */
internal class LinePlate(width: Int, height: Int, private val parts: List<Placed>) : Recorded(width, height) {
    class Placed(val layout: Layout, val x: Float, val y: Float)

    override fun paint(c: Canvas) {
        for (p in parts) {
            c.translate(p.x, p.y)
            p.layout.draw(c)
            c.translate(-p.x, -p.y)
        }
    }
}
