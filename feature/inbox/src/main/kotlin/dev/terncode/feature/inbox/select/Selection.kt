// Ported from T3 packages/client-runtime/src/state/threadSelection.ts at ec4afc4a9 (#49756). MIT, see NOTICE.
package dev.terncode.feature.inbox.select

import androidx.compose.runtime.Immutable
import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.ThreadKey
import dev.terncode.feature.inbox.model.canSnooze

/**
 * Threads picked for one action on all of them. T3's "deleting" phase, which holds the selection while its Delete alert
 * is up, is not needed here: the confirmation is a sheet over the list, and confirming ends the selection.
 */
@Immutable
class Selection private constructor(val active: Boolean, val keys: Set<ThreadKey>) {
    fun has(key: ThreadKey): Boolean = key in keys

    val count: Int get() = keys.size

    fun toggle(key: ThreadKey): Selection {
        if (!active) return this
        return Selection(true, if (key in keys) keys - key else keys + key)
    }

    fun allSelected(visible: List<ThreadKey>): Boolean = active && visible.isNotEmpty() && visible.all { it in keys }

    /** Select all, or none when all are selected already. */
    fun toggleAll(visible: List<ThreadKey>): Selection {
        if (!active) return this
        return Selection(true, if (allSelected(visible)) emptySet() else visible.toSet())
    }

    /** A group's threads: all of them picked, or none when all are picked already. */
    fun toggleSome(some: List<ThreadKey>): Selection {
        if (!active || some.isEmpty()) return this
        return Selection(true, if (some.all { it in keys }) keys - some.toSet() else keys + some)
    }

    /** Without the threads that are no longer in the list. */
    fun prune(available: Set<ThreadKey>): Selection {
        if (!active || keys.isEmpty() || keys.all { it in available }) return this
        return Selection(true, keys.filterTo(HashSet()) { it in available })
    }

    override fun equals(other: Any?): Boolean = other is Selection && active == other.active && keys == other.keys

    override fun hashCode(): Int = keys.hashCode() * 31 + if (active) 1 else 0

    companion object {
        val Idle = Selection(false, emptySet())

        /** From a row's menu with that row selected, or from the filter menu with none. */
        fun enter(first: ThreadKey? = null) = Selection(true, if (first == null) emptySet() else setOf(first))
    }
}

/** The big button of the selection bar. T3's third, Archive, stands there only for machines that cannot settle. */
enum class BulkPrimary { Settle, Unsettle }

/** What each action of the selection bar would act on: only the threads it applies to (T3 `resolveBulkThreadActions`). */
@Immutable
class BulkPlan(
    val count: Int,
    val settle: List<InboxRow>,
    val unsettle: List<InboxRow>,
    val snooze: List<InboxRow>,
    val wake: List<InboxRow>,
    val pin: List<InboxRow>,
    val unpin: List<InboxRow>,
    val regenerate: List<InboxRow>,
    val markUnread: List<InboxRow>,
    val archive: List<InboxRow>,
    val delete: List<InboxRow>,
    val primary: BulkPrimary?,
    /** The second button is Wake when every selected thread is snoozed, else Snooze. */
    val secondaryWake: Boolean,
) {
    /** "Settle" when it acts on every selected thread, "Settle (3)" when on some of them (T3 `isSubset`). */
    fun label(verb: String, targets: List<InboxRow>): String =
        if (count > 0 && targets.isNotEmpty() && targets.size < count) "$verb (${targets.size})" else verb
}

/**
 * T3's plan for a mixed selection. Every machine Tern reaches settles, snoozes and pins, so the per-machine support and
 * permission checks of T3 fall away; a settled thread with a message waiting to go cannot be un-settled.
 */
fun planBulk(rows: List<InboxRow>): BulkPlan {
    val settle = ArrayList<InboxRow>()
    val unsettle = ArrayList<InboxRow>()
    val snooze = ArrayList<InboxRow>()
    val wake = ArrayList<InboxRow>()
    val pin = ArrayList<InboxRow>()
    val unpin = ArrayList<InboxRow>()
    val markUnread = ArrayList<InboxRow>()
    val archive = ArrayList<InboxRow>()
    for (row in rows) {
        if (row.bucket == Bucket.Settled) {
            if (!row.marks.queued) unsettle += row
        } else {
            settle += row
        }
        if (row.bucket == Bucket.Snoozed) wake += row
        if (row.canSnooze) snooze += row
        if (row.place.pinned) unpin += row else pin += row
        if (row.marks.canMarkUnread) markUnread += row
        if (!row.working) archive += row
    }
    val primary = when {
        settle.isNotEmpty() -> BulkPrimary.Settle
        unsettle.isNotEmpty() -> BulkPrimary.Unsettle
        else -> null
    }
    return BulkPlan(
        rows.size, settle, unsettle, snooze, wake, pin, unpin, rows, markUnread, archive, rows, primary,
        secondaryWake = rows.isNotEmpty() && wake.size == rows.size,
    )
}
