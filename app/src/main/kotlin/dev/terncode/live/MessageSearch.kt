// Pending and failed are T3 Code packages/client-runtime/src/state/threadSearch.ts (`isLoading`, `failed`) at 678a906e (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.inbox.model.MessageHit
import dev.terncode.feature.inbox.model.MessageHits

/**
 * The message search of the inbox: the query asked last and what came for it. A fast machine's matches do not wait for a
 * slow one; it is pending until every machine asked has answered, and failed when every one of them failed. Of the lane.
 */
internal class MessageSearch {
    private var asked = ""
    private var waiting = 0
    private var answered = 0
    private var failures = 0

    var hits: MessageHits? = null
        private set

    /** [machines] were asked for [query]; none asked is an answer at once. */
    fun asked(query: String, machines: Int) {
        asked = query
        waiting = machines
        answered = 0
        failures = 0
        hits = MessageHits(query, emptyList(), pending = machines > 0)
    }

    /** What one machine said for [query]; [found] is null when it failed. False when it is of an older query. */
    fun came(query: String, found: List<MessageHit>?): Boolean {
        if (query != asked) return false
        answered++
        if (found == null) failures++
        val all = hits?.threads.orEmpty() + found.orEmpty()
        hits = MessageHits(query, all, pending = answered < waiting, failed = answered >= waiting && failures == waiting)
        return true
    }
}
