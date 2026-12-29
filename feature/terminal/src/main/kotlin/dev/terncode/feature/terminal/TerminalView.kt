package dev.terncode.feature.terminal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.InputType
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import dev.terncode.feature.terminal.vt.Look
import dev.terncode.feature.terminal.vt.Mouse
import dev.terncode.feature.terminal.vt.Row
import kotlin.math.abs
import kotlin.math.ceil

/** Colours as ints. [ansi]: the first sixteen of the palette. */
class TerminalColors(val text: Int, val ground: Int, val cursor: Int, val selection: Int, val ansi: IntArray)

/** Draws one terminal and takes what is typed. Main thread. */
@SuppressLint("ViewConstructor")
internal class TerminalView(context: Context, private val normal: Typeface, private val bold: Typeface) : View(context) {
    var session: TerminalSession? = null
        set(value) {
            if (field === value) return
            field?.changed = {}
            field = value
            scroll = 0f
            select(null)
            value?.changed = {
                followed()
                postInvalidateOnAnimation()
            }
            if (value != null && width > 0) sized()
            invalidate()
        }
    var colors = TerminalColors(-1, -0x1000000, -1, 0x40808080, IntArray(16))
        set(value) {
            field = value
            invalidate()
        }

    /** The next key is held with these, until it was pressed. */
    var ctrl = false
    var alt = false
    var onHeld: () -> Unit = {}
    var onSelection: (Boolean) -> Unit = {}
    var onSize: (Float) -> Unit = {}

    var textSize = 0f
        set(value) {
            if (field == value) return
            field = value
            paint.textSize = value
            paint.typeface = normal
            cellWidth = paint.measureText("MMMMMMMMMM") / 10f
            val m = paint.fontMetrics
            cellHeight = ceil((m.descent - m.ascent) * 1.04f)
            base = -m.ascent + (cellHeight - (m.descent - m.ascent)) / 2f
            if (width > 0) sized()
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val fill = Paint()
    private var cellWidth = 1f
    private var cellHeight = 1f
    private var base = 0f

    /** Pixels above the end; 0 follows it. */
    private var scroll = 0f
    private var total = 0L
    private val scroller = OverScroller(context)
    private var flung = 0

    private class Place(val row: Long, val col: Int)

    private var selectFrom: Place? = null
    private var selectTo: Place? = null
    private val chars = CharArray(1024)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        contentDescription = "Terminal"
    }

    /** For a screen reader: what is shown. */
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.TextView"
        info.text = visible().takeLast(4_000)
    }

    private fun sized() {
        session?.size((width / cellWidth).toInt(), (height / cellHeight).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w > 0 && h > 0) sized()
    }

    /** More rows came: what is looked at stays where it is. */
    private fun followed() {
        val s = session ?: return
        val now = synchronized(s.lock) { s.vt.screen.dropped + s.vt.screen.lines.size }
        if (scroll > 0f) scroll = (scroll + (now - total) * cellHeight).coerceIn(0f, most())
        total = now
    }

    private fun most(): Float = session?.let { s -> synchronized(s.lock) { s.vt.screen.lines.size } * cellHeight - height }?.coerceAtLeast(0f) ?: 0f

    override fun onDraw(canvas: Canvas) {
        val s = session ?: return
        synchronized(s.lock) {
            val vt = s.vt
            val screen = vt.screen
            val ground = if (vt.isInverse) colors.text else colors.ground
            fill.color = ground
            canvas.clipRect(0, 0, width, height)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), fill)
            val lines = screen.lines
            // At the end the grid stands at the top, as in any terminal; else the rows are moved by the scroll.
            val first = screen.above - scroll / cellHeight
            val from = maxOf(0, kotlin.math.floor(first).toInt())
            var y = (from - first) * cellHeight
            var i = from
            while (i < lines.size && y < height) {
                drawRow(canvas, lines[i], y, i + screen.dropped, vt.isInverse)
                y += cellHeight
                i++
            }
            if (vt.isCursorShown && s.phase == Phase.Running) drawCursor(canvas, (screen.above + screen.y - first) * cellHeight, screen.x, screen[screen.y], vt.cursorShape)
        }
    }

    private fun color(c: Int, or: Int): Int = when {
        c == Look.DEFAULT -> or
        c and Look.RGB != 0 -> -0x1000000 or (c and 0xFFFFFF)
        c < 16 -> colors.ansi[c]
        c < 232 -> {
            val n = c - 16
            fun v(i: Int) = if (i == 0) 0 else 55 + i * 40
            -0x1000000 or (v(n / 36) shl 16) or (v(n / 6 % 6) shl 8) or v(n % 6)
        }
        else -> (8 + (c - 232) * 10).let { -0x1000000 or (it shl 16) or (it shl 8) or it }
    }

    private fun drawRow(canvas: Canvas, row: Row, y: Float, number: Long, inverse: Boolean) {
        val text = if (inverse) colors.ground else colors.text
        val ground = if (inverse) colors.text else colors.ground
        val cols = row.cols
        var i = 0
        while (i < cols) {
            val look = row.look[i]
            val fgRaw = row.fg[i]
            val bgRaw = row.bg[i]
            val picked = isSelected(number, i)
            var j = i + 1
            while (j < cols && row.bg[j] == bgRaw && row.fg[j] == fgRaw && (row.look[j] xor look) and LOOKS == 0 && isSelected(number, j) == picked) j++
            val isInverse = look and Look.INVERSE != 0
            var fg = color(if (look and Look.BOLD != 0 && fgRaw in 0..7) fgRaw + 8 else fgRaw, text)
            var bg = color(bgRaw, ground)
            if (isInverse) fg = bg.also { bg = fg }
            if (look and Look.FAINT != 0) fg = blend(fg, bg)
            val x = i * cellWidth
            if (bg != ground || isInverse) {
                fill.color = bg
                canvas.drawRect(x, y, j * cellWidth, y + cellHeight, fill)
            }
            if (picked) {
                fill.color = colors.selection
                canvas.drawRect(x, y, j * cellWidth, y + cellHeight, fill)
            }
            if (look and Look.HIDDEN == 0) {
                paint.color = fg
                paint.typeface = if (look and Look.BOLD != 0) bold else normal
                paint.textSkewX = if (look and Look.ITALIC != 0) -0.2f else 0f
                drawCells(canvas, row, i, j, y, fg)
                if (look and (Look.UNDERLINE or Look.STRIKE) != 0) {
                    fill.color = fg
                    val h = maxOf(1f, cellHeight / 16f)
                    if (look and Look.UNDERLINE != 0) canvas.drawRect(x, y + base + h, j * cellWidth, y + base + 2 * h, fill)
                    if (look and Look.STRIKE != 0) canvas.drawRect(x, y + cellHeight / 2, j * cellWidth, y + cellHeight / 2 + h, fill)
                }
            }
            i = j
        }
    }

    /** Plain letters go out together; everything else stands in its own cell whatever font it comes from. */
    private fun drawCells(canvas: Canvas, row: Row, from: Int, to: Int, y: Float, fg: Int) {
        var i = from
        while (i < to) {
            var n = 0
            while (i + n < to && n < chars.size) {
                val c = row.code[i + n]
                if (c !in 0x20..0x7e && c != 0 || row.mark(i + n) != null || row.look[i + n] and Look.TAIL != 0) break
                chars[n] = if (c == 0) ' ' else c.toChar()
                n++
            }
            if (n > 0) {
                var end = n
                while (end > 0 && chars[end - 1] == ' ') end--
                if (end > 0) canvas.drawText(chars, 0, end, i * cellWidth, y + base, paint)
                i += n
                continue
            }
            val c = row.code[i]
            if (c != 0) {
                val wide = row.look[i] and Look.WIDE != 0
                if (!Boxes.draw(canvas, fill, c, i * cellWidth, y, cellWidth, cellHeight, fg)) {
                    val mark = row.mark(i)
                    val text = String(Character.toChars(c)) + mark.orEmpty()
                    val room = cellWidth * (if (wide) 2 else 1)
                    val needs = paint.measureText(text)
                    val save = canvas.save()
                    if (needs > room * 1.02f) canvas.scale(room / needs, 1f, i * cellWidth, y)
                    canvas.drawText(text, i * cellWidth + maxOf(0f, (room - needs) / 2f), y + base, paint)
                    canvas.restoreToCount(save)
                }
            }
            i++
        }
    }

    private fun drawCursor(canvas: Canvas, y: Float, x: Int, row: Row, shape: Int) {
        if (y > height || y + cellHeight < 0) return
        val wide = x < row.cols && row.look[x] and Look.WIDE != 0
        val w = cellWidth * (if (wide) 2 else 1)
        val left = x * cellWidth
        fill.color = colors.cursor
        when {
            shape == 1 -> canvas.drawRect(left, y + cellHeight - maxOf(2f, cellHeight / 10), left + w, y + cellHeight, fill)
            shape == 2 -> canvas.drawRect(left, y, left + maxOf(2f, cellWidth / 6), y + cellHeight, fill)
            !hasFocus() -> {
                fill.style = Paint.Style.STROKE
                fill.strokeWidth = maxOf(1f, cellHeight / 18)
                canvas.drawRect(left + 1, y + 1, left + w - 1, y + cellHeight - 1, fill)
                fill.style = Paint.Style.FILL
            }
            else -> {
                canvas.drawRect(left, y, left + w, y + cellHeight, fill)
                val c = row.code.getOrElse(x) { 0 }
                if (c != 0) {
                    paint.color = colors.ground
                    paint.typeface = normal
                    paint.textSkewX = 0f
                    canvas.drawText(String(Character.toChars(c)), left, y + base, paint)
                }
            }
        }
    }

    private fun blend(a: Int, b: Int): Int {
        fun part(s: Int) = (((a ushr s) and 255) * 6 + ((b ushr s) and 255) * 4) / 10
        return -0x1000000 or (part(16) shl 16) or (part(8) shl 8) or part(0)
    }

    // Selection

    private fun isSelected(row: Long, col: Int): Boolean {
        val a = selectFrom ?: return false
        val b = selectTo ?: return false
        val (s, e) = if (a.row < b.row || (a.row == b.row && a.col <= b.col)) a to b else b to a
        return when {
            row < s.row || row > e.row -> false
            row == s.row && col < s.col -> false
            row == e.row && col > e.col -> false
            else -> true
        }
    }

    private fun select(p: Place?) {
        val had = selectFrom != null
        selectFrom = p
        selectTo = p
        if (had != (p != null)) onSelection(p != null)
        invalidate()
    }

    fun selectNothing() = select(null)

    fun selected(): String {
        val s = session ?: return ""
        val a = selectFrom ?: return ""
        val b = selectTo ?: return ""
        val (f, t) = if (a.row < b.row || (a.row == b.row && a.col <= b.col)) a to b else b to a
        return synchronized(s.lock) { s.vt.text((f.row - s.vt.screen.dropped).toInt(), f.col, (t.row - s.vt.screen.dropped).toInt(), t.col) }.trimEnd('\n')
    }

    /** What is on the screen now. */
    fun visible(): String {
        val s = session ?: return ""
        return synchronized(s.lock) {
            val from = maxOf(0, (s.vt.screen.above - scroll / cellHeight).toInt())
            s.vt.text(from, 0, minOf(from + s.vt.rows - 1, s.vt.screen.lines.lastIndex), s.vt.cols - 1)
        }.trimEnd()
    }

    private fun placeAt(x: Float, y: Float): Place? {
        val s = session ?: return null
        return synchronized(s.lock) {
            val row = (s.vt.screen.above - scroll / cellHeight + y / cellHeight).toInt().coerceIn(0, s.vt.screen.lines.lastIndex)
            Place(row + s.vt.screen.dropped, (x / cellWidth).toInt().coerceIn(0, s.vt.cols - 1))
        }
    }

    /** From a word's first to its last letter. */
    private fun selectWord(p: Place) {
        val s = session ?: return
        val (a, b) = synchronized(s.lock) {
            val row = s.vt.screen.lines.getOrNull((p.row - s.vt.screen.dropped).toInt()) ?: return
            fun isWord(i: Int) = row.code[i].let { it > 0x20 && it.toChar() !in "\"'()[]{}<>|,;" }
            var from = p.col
            var to = p.col
            if (isWord(p.col)) {
                while (from > 0 && isWord(from - 1)) from--
                while (to < row.cols - 1 && isWord(to + 1)) to++
            }
            from to to
        }
        select(Place(p.row, a))
        selectTo = Place(p.row, b)
        invalidate()
    }

    // Touch

    private var isSelecting = false
    private val scaler = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        /** Small steps add up, though the size moves only by larger ones. */
        private var pinched = 0f

        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            pinched = textSize
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            pinched *= d.scaleFactor
            onSize(pinched)
            return true
        }
    })
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            wheel = 0f
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (selectFrom != null) {
                select(null)
                return true
            }
            val s = session ?: return true
            val (mouse, sgr) = synchronized(s.lock) { s.vt.mouse to s.vt.mouseSgr }
            if (mouse != Mouse.Off && scroll == 0f) {
                val x = (e.x / cellWidth).toInt()
                val y = (e.y / cellHeight).toInt()
                s.write(Keys.mouse(0, x, y, press = true, sgr) + Keys.mouse(0, x, y, press = false, sgr))
            }
            showKeyboard()
            performClick()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            isSelecting = true
            placeAt(e.x, e.y)?.let(::selectWord)
        }

        override fun onScroll(first: MotionEvent?, e: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!isSelecting && !scaler.isInProgress) move(-dy, e.x, e.y)
            return true
        }

        override fun onFling(first: MotionEvent?, e: MotionEvent, vx: Float, vy: Float): Boolean {
            if (isSelecting || abs(vy) < abs(vx)) return true
            flung = 0
            at = e.x to e.y
            scroller.fling(0, 0, 0, vy.toInt(), 0, 0, -100_000, 100_000)
            postInvalidateOnAnimation()
            return true
        }
    })
    private var wheel = 0f
    private var at = 0f to 0f

    /** Down by [dy] pixels: through what is kept, or as the program wants it. */
    private fun move(dy: Float, x: Float, y: Float) {
        val s = session ?: return
        val (mouse, sgr, alternate) = synchronized(s.lock) { Triple(s.vt.mouse, s.vt.mouseSgr, s.vt.isAlternate) }
        if (mouse == Mouse.Off && !alternate) {
            scroll = (scroll + dy).coerceIn(0f, most())
            invalidate()
            return
        }
        wheel += dy
        val steps = (wheel / cellHeight).toInt()
        if (steps == 0) return
        wheel -= steps * cellHeight
        val one = if (mouse != Mouse.Off) Keys.mouse(if (steps > 0) 64 else 65, (x / cellWidth).toInt().coerceAtLeast(0), (y / cellHeight).toInt().coerceAtLeast(0), press = true, sgr)
        else Keys.of(if (steps > 0) KeyEvent.KEYCODE_DPAD_UP else KeyEvent.KEYCODE_DPAD_DOWN, false, false, false, synchronized(s.lock) { s.vt.keysOfApp }).orEmpty()
        s.write(one.repeat(minOf(abs(steps), 20)))
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        val dy = scroller.currY - flung
        flung = scroller.currY
        move(dy.toFloat(), at.first, at.second)
        if (scroll <= 0f && dy < 0 && session?.let { synchronized(it.lock) { !it.vt.isAlternate } } == true) scroller.forceFinished(true)
        postInvalidateOnAnimation()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent?.requestDisallowInterceptTouchEvent(true)
        if (isSelecting) {
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (e.y < 0) move(cellHeight, e.x, e.y) else if (e.y > height) move(-cellHeight, e.x, e.y)
                    selectTo = placeAt(e.x, e.y)
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isSelecting = false
                    gestures.onTouchEvent(e)
                }
            }
            return true
        }
        scaler.onTouchEvent(e)
        gestures.onTouchEvent(e)
        return true
    }

    fun showKeyboard() {
        if (session?.watching == true) return
        requestFocus()
        context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0)
    }

    // Keys

    /** Typed: goes out, with what is held. */
    fun type(text: String) {
        val s = session ?: return
        if (text.isEmpty()) return
        val out = if (ctrl || alt) Keys.with(text, ctrl, alt) else text.replace('\n', '\r')
        release()
        toEnd()
        s.write(out)
    }

    fun key(code: Int, shift: Boolean = false) {
        val s = session ?: return
        val out = Keys.of(code, shift, alt, ctrl, synchronized(s.lock) { s.vt.keysOfApp }) ?: return
        release()
        toEnd()
        s.write(out)
    }

    private fun toEnd() {
        if (selectFrom != null) select(null)
        if (scroll == 0f) return
        scroll = 0f
        invalidate()
    }

    private fun release() {
        if (!ctrl && !alt) return
        ctrl = false
        alt = false
        onHeld()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val s = session ?: return super.onKeyDown(keyCode, event)
        if (keyCode == KeyEvent.KEYCODE_BACK || event.isSystem) return super.onKeyDown(keyCode, event)
        val c = event.isCtrlPressed || ctrl
        val a = event.isAltPressed || alt
        Keys.of(keyCode, event.isShiftPressed, a, c, synchronized(s.lock) { s.vt.keysOfApp })?.let {
            release()
            toEnd()
            s.write(it)
            return true
        }
        val unicode = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON).inv())
        if (unicode <= 0 || unicode and android.view.KeyCharacterMap.COMBINING_ACCENT != 0) return super.onKeyDown(keyCode, event)
        release()
        toEnd()
        s.write(Keys.with(String(Character.toChars(unicode)).let { if (c) it.lowercase() else it }, c, a))
        return true
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        out.imeOptions = EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        return Typed()
    }

    /** A field without words: what is being composed goes out when it is done. */
    private inner class Typed : BaseInputConnection(this, false) {
        private var composing = ""

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            composing = ""
            type(text.toString())
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            composing = text.toString()
            return true
        }

        override fun finishComposingText(): Boolean {
            val left = composing
            composing = ""
            type(left)
            return true
        }

        override fun deleteSurroundingText(before: Int, after: Int): Boolean {
            if (composing.isNotEmpty()) composing = composing.dropLast(before) else repeat(minOf(before, 100)) { key(KeyEvent.KEYCODE_DEL) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) this@TerminalView.onKeyDown(event.keyCode, event)
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            key(KeyEvent.KEYCODE_ENTER)
            return true
        }
    }

    override fun onFocusChanged(gained: Boolean, direction: Int, previous: android.graphics.Rect?) {
        super.onFocusChanged(gained, direction, previous)
        val s = session
        if (s != null && synchronized(s.lock) { s.vt.focusWanted }) s.write(if (gained) "\u001b[I" else "\u001b[O")
        invalidate()
    }

    private companion object {
        const val LOOKS = Look.BOLD or Look.FAINT or Look.ITALIC or Look.UNDERLINE or Look.INVERSE or Look.HIDDEN or Look.STRIKE
    }
}
