// Ported from T3 packages/client-runtime/src/state/threadUndo.ts (`planThreadUndo`) at 2fe9f9329; the placement after
// Settle at c91eac11d (#50606). MIT, see NOTICE.
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable

/** What an undo puts back, as the machine said it: ISO times and order keys of the thread before the action. */
@Immutable
data class PlaceMemo(
    val pinnedAt: String? = null,
    val pinOrderKey: String? = null,
    val activeOrderKey: String? = null,
    val unsettledAt: String? = null,
    val snoozedUntil: String? = null,
)

/** One command of an undo. Sent in order; a step after one that failed is not sent. */
sealed interface UndoStep {
    /** [known]: the thread was known, so `restoreUnsettledAt` is sent, null included; else it is left out. */
    data class Unsettle(val restoreUnsettledAt: String?, val known: Boolean) : UndoStep

    data object Unsnooze : UndoStep

    /** [known] with a null [orderKey]: a pin that had no order of its own. Not [known]: the pin goes on top. */
    data class Pin(val orderKey: String?, val known: Boolean) : UndoStep

    data class ReorderActive(val orderKey: String) : UndoStep

    /** Not sent once [until] has passed: the machine refuses an expired snooze. */
    data class Snooze(val until: String) : UndoStep
}

enum class UndoKind { Settle, Snooze, Unpin }

/** What undoes [kind] on a thread that stood as [memo] says; null when the row came from the cache. */
fun planUndo(kind: UndoKind, memo: PlaceMemo?): List<UndoStep> {
    if (kind == UndoKind.Snooze) return listOf(UndoStep.Unsnooze)
    val pin = UndoStep.Pin(memo?.pinOrderKey, known = memo != null)
    // Pinning clears a snooze on the machine: it is put back after the pin.
    val snooze = memo?.snoozedUntil?.let { listOf(UndoStep.Snooze(it)) }.orEmpty()
    if (kind == UndoKind.Unpin) return listOf(pin) + snooze
    // Settling clears the pin and the place set by hand in Active; a pinned thread gets both back, for when it is unpinned.
    // The machine refuses to reorder a pinned thread, so the place in Active goes first.
    val active = memo?.activeOrderKey?.let { listOf(UndoStep.ReorderActive(it)) }.orEmpty()
    val placement = if (memo?.pinnedAt != null) active + pin else active
    return listOf(UndoStep.Unsettle(memo?.unsettledAt, known = memo != null)) + placement + snooze
}
