package dev.terncode.live

import android.os.Handler
import android.os.Looper
import dev.terncode.feature.inbox.model.SnoozePreset
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.settle.Triage
import dev.terncode.feature.thread.view.ThreadAction
import java.time.ZoneId

/**
 * Settle, Snooze and Pin from the thread's own menu, which goes back to the list first: there the row slides off as the
 * list does it, and the same undo notice stands at the bottom (T3 mobile has no Settle inside a thread; this keeps ours
 * and makes it behave as the list's).
 */
internal fun LiveInbox.fromThread(key: ThreadKey, action: ThreadAction) {
    val memo = row(key)?.place?.memo
    val run = {
        val triage = Triage(this)
        when (action) {
            is ThreadAction.Pin -> if (action.on) triage.pin(key) else triage.unpin(key, memo)
            ThreadAction.Settle -> triage.settle(key, memo)
            ThreadAction.Snooze -> triage.snooze(key, SnoozePreset.Tomorrow.at(System.currentTimeMillis(), ZoneId.systemDefault()))
            else -> Unit
        }
    }
    // The undo and the rows on screen are the main thread's.
    if (Looper.myLooper() == Looper.getMainLooper()) run() else Handler(Looper.getMainLooper()).post(run)
}
