package dev.terncode.store

import dev.terncode.protocol.model.ShellThread
import java.time.Instant
import java.time.format.DateTimeParseException

/**
 * Where a row stands in the inbox. [line] is the inbox's own short form of what the row shows; the store keeps it and
 * hands it back unread.
 */
class InboxColumns(val bucket: Long, val sortKey: Long, val unread: Boolean = false, val line: String = "")

/** The inbox's rules, given by the app. Called on the store's writer thread: pure, and quick. */
fun interface InboxRules {
    fun columns(environmentId: String, thread: ShellThread, nowMillis: Long): InboxColumns
}

/** For the command line and for tests: what waits for the user, what works, the rest by time, what is settled. */
object PlainInboxRules : InboxRules {
    override fun columns(environmentId: String, thread: ShellThread, nowMillis: Long) = InboxColumns(
        when {
            thread.settledAt != null -> SETTLED
            thread.pendingRuntimeRequest != null -> NEEDS_YOU
            thread.activeRunId != null -> WORKING
            else -> RECENT
        },
        millis(thread.latestUserMessageAt ?: thread.updatedAt),
    )

    private fun millis(text: String): Long = try {
        if (text.isEmpty()) 0 else Instant.parse(text).toEpochMilli()
    } catch (_: DateTimeParseException) {
        0
    }

    private const val NEEDS_YOU = 0L
    private const val WORKING = 1L
    private const val RECENT = 2L
    private const val SETTLED = 4L
}

/** One row as the store has it; enough to draw it. */
class StoredInboxRow(
    val environmentId: String,
    val threadId: String,
    val projectId: String,
    val title: String,
    val place: InboxColumns,
    val about: StoredRowAbout,
)

class StoredRowAbout(val updatedAt: String, val status: String, val provider: String, val pinnedAt: String?, val parentThreadId: String?)

/** What was on the screen when the app was left. */
data class LaunchScreen(val screen: String, val environmentId: String? = null, val threadId: String? = null)

/** The last rows of a thread as they were drawn. [payload] is the thread screen's own form of [renderVersion]. */
class ThreadTail(val sequence: Long, val renderVersion: Long, val scrollAnchor: String?, val payload: ByteArray)

/** All the first frame needs, in one read. */
class LaunchState(val screen: LaunchScreen?, val inbox: List<StoredInboxRow>, val tail: ThreadTail?)
