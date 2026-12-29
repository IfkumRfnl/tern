// Ported from T3 Code apps/mobile/src/features/threads/threadMessageJump.ts at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.feature.thread.view

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A message search pick opens its thread at that message. The thread's screen takes the request while it shows that thread.
 * A request whose thread never showed lapses, so that a later plain open does not jump. Main thread.
 */
object ThreadJumps {
    private class Pending(val environmentId: String, val threadId: String, val messageId: String, val at: Long)

    /** Read in snapshots: a screen that shows the thread already sees a new request. */
    private var pending: Pending? by mutableStateOf(null)

    /** [now]: for tests. */
    fun request(environmentId: String, threadId: String, messageId: String, now: Long = System.currentTimeMillis()) {
        pending = Pending(environmentId, threadId, messageId, now)
    }

    /** A request for this thread waits. */
    fun waits(environmentId: String, threadId: String): Boolean = pending.let { it != null && it.environmentId == environmentId && it.threadId == threadId }

    /** The message this thread should open at, once: the request is over with it. */
    fun take(environmentId: String, threadId: String, now: Long = System.currentTimeMillis()): String? {
        val p = pending?.takeIf { it.environmentId == environmentId && it.threadId == threadId } ?: return null
        pending = null
        return p.messageId.takeIf { now - p.at < LAPSE_MS }
    }

    private const val LAPSE_MS = 30_000L
}
