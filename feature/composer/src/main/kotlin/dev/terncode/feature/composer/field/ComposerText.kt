package dev.terncode.feature.composer.field

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Stable
import androidx.compose.ui.text.TextRange

/**
 * The text of the composer, whatever draws and edits it. Everything outside [ComposerField] knows only this, so a
 * platform `EditText` can take the field's place if its latency on the phone asks for that. Reads are snapshot reads.
 */
@Stable
interface ComposerText {
    val text: CharSequence

    /** Where the next letter goes; -1 while a range is selected. */
    val cursor: Int

    fun set(text: String, cursor: Int = text.length)

    /** Puts [with] in place of a range and the cursor behind it. */
    fun replace(start: Int, end: Int, with: String)
}

/** [ComposerText] of Compose's own field. */
internal class FieldText(text: String = "") : ComposerText {
    val editor = TextFieldState(text)

    override val text: CharSequence get() = editor.text
    override val cursor: Int get() = editor.selection.let { if (it.collapsed) it.end else -1 }

    val selection: TextRange get() = editor.selection

    override fun set(text: String, cursor: Int) = editor.edit {
        replace(0, length, text)
        selection = TextRange(cursor.coerceIn(0, length))
    }

    override fun replace(start: Int, end: Int, with: String) = editor.edit {
        val from = start.coerceIn(0, length)
        replace(from, end.coerceIn(from, length), with)
        selection = TextRange(from + with.length)
    }
}
