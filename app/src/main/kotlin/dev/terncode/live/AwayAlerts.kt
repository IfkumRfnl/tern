// When a thread is worth a notification follows T3 Code infra/relay/src/agentActivity/agentActivityAlerts.ts and
// packages/shared/src/agentAwareness.ts at bd8b92385 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.inbox.model.Bucket
import dev.terncode.feature.inbox.model.InboxRow
import dev.terncode.feature.inbox.model.RowStatusKind
import dev.terncode.feature.inbox.model.ThreadKey

/** One notification. [asks]: the agent waits for the user or has failed; else it has finished. */
internal class AwayAlert(val key: ThreadKey, val title: String, val words: String, val asks: Boolean, val before: String)

/**
 * What changed between two looks at the inbox that the user is to be told of. The first look at a machine tells nothing, nor
 * does a row whose machine is away or still checks in: that is old news. One thread at a time.
 */
internal class AwayAlerts {
    private sealed interface Stand {
        data object Quiet : Stand
        data object Busy : Stand
        data class Asks(val what: String) : Stand
        data class Ended(val badly: Boolean) : Stand
    }

    private class Seen(val stand: Stand, val at: Long)

    private val before = HashMap<ThreadKey, Seen>()
    private val known = HashSet<String>()

    /** [post]: in the order of the list. [over]: what was told of these does not hold any more. */
    class Looked(val post: List<AwayAlert>, val over: List<ThreadKey>)

    /** [live]: the machines whose rows are what they say now. What the phone has kept of the others is not all of their rows. */
    fun look(rows: List<InboxRow>, live: Set<String>): Looked {
        val post = ArrayList<AwayAlert>()
        val over = ArrayList<ThreadKey>()
        val news = HashSet<String>()
        for (row in rows) {
            val now = standOf(row) ?: continue
            if (row.key.environmentId in live) news += row.key.environmentId
            val last = before.put(row.key, Seen(now, row.time.activityAt))
            if (last?.stand == now && last.at == row.time.activityAt) continue
            if (last != null && last.stand != now && (last.stand is Stand.Asks || last.stand is Stand.Ended)) over += row.key
            if (isNews(last, now, row)) post += alert(row, now, last?.stand)
        }
        known += news
        return Looked(post, over)
    }

    /** Null: nothing is known of it now. */
    private fun standOf(row: InboxRow): Stand? {
        if (row.syncing) return null
        return when (row.status?.kind) {
            RowStatusKind.Connecting, RowStatusKind.Reconnecting, RowStatusKind.Offline -> null
            RowStatusKind.Approval, RowStatusKind.Input, RowStatusKind.NeedsYou, RowStatusKind.Request -> Stand.Asks(row.request?.id ?: row.status!!.kind.name)
            RowStatusKind.Failed, RowStatusKind.Limited -> Stand.Ended(true)
            else -> when {
                row.busy -> Stand.Busy
                // Not a run the user stopped, nor a scheduled check that had nothing to say.
                row.place.unread && row.marks.canMarkUnread && row.bucket != Bucket.Snoozed && row.bucket != Bucket.Settled -> Stand.Ended(false)
                else -> Stand.Quiet
            }
        }
    }

    private fun isNews(last: Seen?, now: Stand, row: InboxRow): Boolean = when (now) {
        is Stand.Asks -> if (last == null) row.key.environmentId in known else last.stand != now
        // Marked as unread by hand it has not moved; a run that came and went while the machine was out of reach has.
        is Stand.Ended -> last != null && (last.stand == Stand.Busy || last.stand is Stand.Asks || row.time.activityAt > last.at)
        else -> false
    }

    private fun alert(row: InboxRow, now: Stand, last: Stand?): AwayAlert {
        val what = if (now == Stand.Ended(false)) RowStatusKind.Done.words else row.status?.kind?.words.orEmpty()
        return AwayAlert(row.key, row.title, listOf(what, row.project.name).filter { it.isNotEmpty() }.joinToString(": "), now != Stand.Ended(false), last?.toString() ?: "unknown")
    }
}
