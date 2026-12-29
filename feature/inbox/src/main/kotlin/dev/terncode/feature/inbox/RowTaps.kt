package dev.terncode.feature.inbox

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateMapOf
import dev.terncode.feature.inbox.model.AnswerPhase
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.RowAnswer
import java.util.concurrent.atomic.AtomicLong

/** Taps on Allow and Deny that the rows have not heard of yet: shown in the next frame. Main thread. */
@Stable
internal class RowTaps {
    private val tapped = mutableStateMapOf<String, RowAnswer>()

    /** What the row says, unless it has not heard of the last tap. */
    fun answer(row: InboxRow): RowAnswer {
        val said = row.request?.answer ?: return RowAnswer()
        return tapped[keyOf(row)]?.takeIf { it.tap > said.tap } ?: said
    }

    /** The number of the tap; null where an answer stands, or there is nothing to answer. */
    fun tap(row: InboxRow, allow: Boolean): Long? {
        if (row.request == null || answer(row).stands) return null
        if (tapped.size > MOST) tapped.clear()
        return NUMBERS.incrementAndGet().also { tapped[keyOf(row)] = RowAnswer(AnswerPhase.Going, allow, it) }
    }

    private fun keyOf(row: InboxRow) = row.key.text + row.request?.id

    private companion object {
        const val MOST = 64

        /** Of the process: an activity that is made anew goes on counting. */
        val NUMBERS = AtomicLong()
    }
}
