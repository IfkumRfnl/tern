// After T3 Code apps/mobile/src/state/pending-new-tasks-model.ts and features/threads/thread-list-v2-items.tsx
// (ThreadListV2PendingRow) at 2fe9f9329. MIT, see NOTICE.
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable

/**
 * A new thread that has not reached its machine: one queued for a machine that is not there ([threadId] is the thread it
 * makes), or the new thread's draft. They lead the list under "Unsent", drafts first, then the newest ([orderUnsent]).
 */
@Immutable
data class UnsentTask(
    /** `pending-task:<message id>` or `draft-task:<draft key>`, as T3 keys the rows. */
    val key: String,
    val isDraft: Boolean,
    val title: String,
    val environmentId: String,
    val threadId: String? = null,
    val project: RowProject? = null,
    val branch: String? = null,
    val createdAt: Long = 0,
)

/** T3's order: drafts first, then the newest, then by key. */
fun orderUnsent(tasks: List<UnsentTask>): List<UnsentTask> =
    tasks.sortedWith(compareByDescending<UnsentTask> { it.isDraft }.thenByDescending { it.createdAt }.thenBy { it.key })

/** T3 `deriveUnsentThreadTitle`: the first words, or how many attachments there are when there are no words. */
fun unsentTitle(text: String, attachments: Int): String {
    val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
    if (line == null) return if (attachments == 0) "New thread" else if (attachments == 1) "1 attachment" else "$attachments attachments"
    return if (line.length <= MOST_TITLE) line else line.take(MOST_TITLE - 3).trimEnd() + "..."
}

private const val MOST_TITLE = 72
