package dev.terncode.feature.thread.text

import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.feature.thread.model.CodeInfo
import dev.terncode.feature.thread.model.CodeWrap
import dev.terncode.feature.thread.model.DiffLine
import dev.terncode.feature.thread.model.diffLines
import dev.terncode.markdown.CodeKind
import dev.terncode.markdown.Limits
import dev.terncode.markdown.highlight.Highlight
import kotlin.math.max

/**
 * A whole piece of code for the full-screen viewer: cut into pieces of 40 lines, each shaped, coloured and recorded on
 * the text thread before it comes on screen. Main thread, unless it says otherwise.
 */
@Stable
internal class ViewerCode(private val look: Look, private val info: CodeInfo, code: String, private val colours: CodeMaker) {
    private class Piece(val text: String, val diff: List<DiffLine>?, val first: Int, val lines: Int) {
        @Volatile
        var plate: Recorded? = null

        @Volatile
        var colours: Highlight? = null
    }

    private val pieces: List<Piece> = cut(code)
    private val start = look.px(NUMBERS)
    private val columns = max(1, ((look.width - start - look.gutter) / look.viewer.advance).toInt())
    private val widest = pieces.maxOf { p -> if (p.diff != null) 0 else p.text.split('\n').maxOf { it.length } }

    /** Raised when a piece is drawn differently. */
    private var round by mutableIntStateOf(0)
    var wrapped by mutableStateOf(false)
        private set
    val count: Int get() = pieces.size
    private var from = 0
    private var to = 0

    init {
        // Until the colours are there it is drawn without them: same letters, same places.
        if (info.kind == CodeKind.CODE && !info.isDiff) TextThread.run { colourAll() }
    }

    private fun cut(code: String): List<Piece> {
        var first = 1
        if (info.isDiff) return diffLines(code).chunked(Limits.CHUNK_LINES).map { Piece("", it, 0, it.size) }.ifEmpty { listOf(Piece("", emptyList(), 0, 0)) }
        return CodeWrap.withoutTabs(code).split('\n').chunked(Limits.CHUNK_LINES).map { Piece(it.joinToString("\n"), null, first, it.size).also { p -> first += p.lines } }
    }

    /** Text thread: one piece after the other, each from the state the one before it ended with. */
    private fun colourAll() {
        var state = 0
        for (p in pieces) {
            val h = colours.colours(p.text, info.language, keep = true, now = true, state = state) ?: return
            p.colours = h
            p.plate = null
            state = h.state
        }
        TextThread.main.post { moveTo(from, to) }
    }

    fun text(i: Int): String = pieces[i].let { p -> p.diff?.joinToString("\n") { it.text } ?: p.text }

    fun height(i: Int): Int {
        round
        val p = pieces[i]
        if (p.diff != null) return p.lines * look.diffText.line
        if (wrapped && CodeWrap.isCells(p.text)) return CodeWrap.count(p.text, columns) * look.viewer.line
        return plate(p).height
    }

    fun reach(width: Int): Float {
        round
        if (wrapped) return 0f
        val most = if (info.isDiff) pieces.maxOf { it.plate?.width ?: 0 } else (start + widest * look.viewer.advance + look.gutter).toInt()
        return max(0f, (most - width).toFloat())
    }

    fun draw(c: Canvas, i: Int, x: Float) {
        round
        plate(pieces[i]).draw(c, x, 0f)
    }

    private fun plate(p: Piece): Recorded = p.plate ?: make(p).also { p.plate = it }

    private fun make(p: Piece): Recorded {
        if (p.diff != null) return DiffPlate.of(look, p.diff, look.width)
        val wrap = if (wrapped) columns else 0
        val body = CodePlates.of(look, CodePiece(p.text, p.colours, wrap), look.width - start, look.viewer)
        return NumberedPlate(look, body, start, p.text, p.first, wrap)
    }

    /** What is on screen and around it is recorded, the rest forgotten. */
    fun moveTo(first: Int, last: Int) {
        for (i in from..minOf(to, pieces.lastIndex)) if (i < first || i > last) pieces[i].plate?.forget()
        from = first
        to = last
        TextThread.run {
            for (i in pieces.indices) {
                val p = pieces[i]
                if (i in first - BEHIND..last + AHEAD) plate(p).record() else p.plate = null
            }
            TextThread.main.post { round++ }
        }
    }

    fun toggleWrap() {
        wrapped = !wrapped
        for (p in pieces) p.plate = null
        moveTo(from, to)
    }

    companion object {
        /** `.vl`: the numbers' column of 44 dp. */
        const val NUMBERS = 44f
        private const val BEHIND = 3
        private const val AHEAD = 6
    }
}

/** Code with the numbers of its lines, which move with it. */
internal class NumberedPlate(private val look: Look, private val body: Recorded, private val start: Int, private val text: String, private val first: Int, private val columns: Int) :
    Recorded(start + body.width, body.height) {
    override fun paint(c: Canvas) {
        val pen = look.pens.get()!!.number
        pen.color = look.lineNumber.paint.color
        pen.textAlign = Paint.Align.RIGHT
        val x = (start - look.px(14f)).toFloat()
        var row = 0
        var from = 0
        var number = first
        while (from <= text.length) {
            val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
            c.drawText((number++).toString(), x, (row * look.viewer.line + look.viewer.baseline).toFloat(), pen)
            row += if (columns > 0) CodeWrap.starts(text, from, end, columns).size else 1
            from = end + 1
        }
        body.draw(c, start.toFloat(), 0f)
    }
}
