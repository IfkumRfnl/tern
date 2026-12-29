// Large pasted text as a file is ported from T3 Code packages/client-runtime/src/textPaste.ts (pastedTextDisposition,
// nextPastedTextFileName) and apps/mobile/src/features/threads/ThreadComposer.tsx (onPasteText) at 678a906e (MIT, see NOTICE).
package dev.terncode.feature.composer.field

import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import dev.terncode.sync.outbox.OutboxLimits

object PastedText {
    /** T3's PASTED_TEXT_ATTACHMENT_THRESHOLD_BYTES: counted in characters and in UTF-8 bytes. */
    const val THRESHOLD = 32 * 1024

    const val TOO_LARGE = "Pasted text is too large for this message. Remove some text or an attachment, then paste again."

    fun isLarge(text: String): Boolean = text.length >= THRESHOLD || utf8(text) >= THRESHOLD

    fun utf8(text: String): Int = text.toByteArray(Charsets.UTF_8).size

    /** `pasted-text.txt`, then `pasted-text-2.txt`, … */
    fun nextName(existing: List<String>): String {
        val names = existing.mapTo(HashSet()) { it.lowercase() }
        if ("pasted-text.txt" !in names) return "pasted-text.txt"
        return generateSequence(2) { it + 1 }.map { "pasted-text-$it.txt" }.first { it !in names }
    }
}

/**
 * One insertion that is large, or that would make the message longer than T3 takes, goes to [onPaste] first: true when
 * it took it, and the field stays as it was. A paste with a key in it stays, and [onKeys] hears of it. Typing and the keyboard's corrections never come here.
 */
internal class PasteCatch(private val onKeys: (KeyPaste, String) -> Unit = { _, _ -> }, private val onPaste: (text: String, exceeds: Boolean) -> Boolean) : InputTransformation {
    override fun TextFieldBuffer.transformInput() {
        if (changes.changeCount != 1) return
        val range = changes.getRange(0)
        val inserted = range.length
        val exceeds = length > OutboxLimits.TEXT
        if (inserted in PastedKeys.LEAST until PastedText.THRESHOLD && !exceeds) {
            val now = asCharSequence().toString()
            PastedKeys.inEdit(originalText.toString(), now)?.let { return onKeys(it, now) }
        }
        if (inserted < 2 || (inserted < PastedText.THRESHOLD / 4 && !exceeds)) return
        val text = asCharSequence().substring(range.min, range.max)
        if (!exceeds && !PastedText.isLarge(text)) return
        if (onPaste(text, exceeds)) revertAllChanges()
    }
}

/** T3's PROVIDER_SEND_TURN_MAX_ATTACHMENTS, and the largest file the phone uploads (AttachDesk). */
internal object AttachLimits {
    const val MOST = 100
    const val MOST_FILE = 50 shl 20
}
