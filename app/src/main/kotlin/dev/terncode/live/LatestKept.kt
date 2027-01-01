package dev.terncode.live

import dev.terncode.feature.inbox.model.ThreadKey
import java.util.concurrent.ConcurrentHashMap

/** Up to which activity of its row a thread is kept on this phone, since the app was started. Any thread. */
internal class LatestKept {
    private val kept = ConcurrentHashMap<ThreadKey, Long>()

    fun put(key: ThreadKey, activityAt: Long) {
        kept[key] = activityAt
    }

    /** Whether nothing has happened in [key] since it was kept. */
    fun has(key: ThreadKey, activityAt: Long): Boolean = (kept[key] ?: return false) >= activityAt
}
