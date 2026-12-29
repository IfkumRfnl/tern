package dev.terncode.feature.terminal

import android.view.KeyEvent

/** What keys say to a program, as xterm does it. */
internal object Keys {
    /** [app]: the program asked for the other form of arrows. Null for a key that has no such form. */
    fun of(code: Int, shift: Boolean, alt: Boolean, ctrl: Boolean, app: Boolean): String? {
        val m = 1 + (if (shift) 1 else 0) + (if (alt) 2 else 0) + (if (ctrl) 4 else 0)
        return when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> arrow('A', m, app)
            KeyEvent.KEYCODE_DPAD_DOWN -> arrow('B', m, app)
            KeyEvent.KEYCODE_DPAD_RIGHT -> arrow('C', m, app)
            KeyEvent.KEYCODE_DPAD_LEFT -> arrow('D', m, app)
            KeyEvent.KEYCODE_MOVE_HOME -> arrow('H', m, app)
            KeyEvent.KEYCODE_MOVE_END -> arrow('F', m, app)
            KeyEvent.KEYCODE_PAGE_UP -> tilde(5, m)
            KeyEvent.KEYCODE_PAGE_DOWN -> tilde(6, m)
            KeyEvent.KEYCODE_INSERT -> tilde(2, m)
            KeyEvent.KEYCODE_FORWARD_DEL -> tilde(3, m)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (alt) "\u001b\r" else "\r"
            KeyEvent.KEYCODE_TAB -> if (shift) "\u001b[Z" else "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            KeyEvent.KEYCODE_DEL -> (if (alt) "\u001b" else "") + (if (ctrl) "\b" else "\u007f")
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F4 -> {
                val c = 'P' + (code - KeyEvent.KEYCODE_F1)
                if (m == 1) "\u001bO$c" else "\u001b[1;$m$c"
            }
            in KeyEvent.KEYCODE_F5..KeyEvent.KEYCODE_F12 -> tilde(FN[code - KeyEvent.KEYCODE_F5], m)
            else -> null
        }
    }

    private val FN = intArrayOf(15, 17, 18, 19, 20, 21, 23, 24)

    private fun arrow(c: Char, m: Int, app: Boolean) = if (m > 1) "\u001b[1;$m$c" else if (app) "\u001bO$c" else "\u001b[$c"

    private fun tilde(n: Int, m: Int) = if (m > 1) "\u001b[$n;$m~" else "\u001b[$n~"

    /** A character with control and alt held. */
    fun with(text: String, ctrl: Boolean, alt: Boolean): String {
        val c = text.firstOrNull() ?: return text
        val held = if (!ctrl || text.length != 1) text else when (c) {
            in 'a'..'z' -> (c - 'a' + 1).toChar().toString()
            in '@'..'_' -> (c - '@').toChar().toString()
            ' ', '2' -> "\u0000"
            '3' -> "\u001b"
            '4' -> "\u001c"
            '5' -> "\u001d"
            '6' -> "\u001e"
            '7', '/', '-' -> "\u001f"
            '8', '?' -> "\u007f"
            else -> text
        }
        return if (alt) "\u001b$held" else held
    }

    /** A mouse event at a cell, counted from 0. [button]: 0 left, 64 wheel up, 65 wheel down. */
    fun mouse(button: Int, x: Int, y: Int, press: Boolean, sgr: Boolean): String =
        if (sgr) "\u001b[<$button;${x + 1};${y + 1}${if (press) 'M' else 'm'}"
        else if (x > 222 || y > 222) ""
        else "\u001b[M${(32 + if (press) button else 3).toChar()}${(33 + x).toChar()}${(33 + y).toChar()}"
}
