package dev.terncode.feature.inbox.row

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot

/**
 * Where the finger last came down on a row, and whether a button of the row took it: a swipe never starts on a button,
 * and the long-press menu opens at the finger.
 */
internal class RowTouch {
    private var button = -1L
    internal var coordinates: LayoutCoordinates? = null
    internal var down = Offset.Zero

    /** Called by the buttons, which see the event first. */
    fun onButton(time: Long) {
        button = time
    }

    internal fun tookButton(time: Long) = button == time

    /** 40 dp wide at the finger, as the prototype anchors its menu. Pixels in the root. */
    fun anchor(density: Float): Rect {
        val at = (coordinates?.takeIf { it.isAttached }?.positionInRoot() ?: Offset.Zero) + down
        return Rect(at.x - 20 * density, at.y, at.x + 20 * density, at.y)
    }
}

/** The one row of the list that stands open: opening another, a tap on another row or a scroll closes it (T3 HomeScreen). */
internal class OpenRow {
    private var owner: Any? = null
    private var closing: (() -> Unit)? = null

    fun opened(by: Any, closer: () -> Unit) {
        if (owner !== by) close()
        owner = by
        closing = closer
    }

    fun closed(by: Any) {
        if (owner !== by) return
        owner = null
        closing = null
    }

    fun isOther(than: Any) = owner != null && owner !== than

    fun close() {
        val c = closing
        owner = null
        closing = null
        c?.invoke()
    }
}
