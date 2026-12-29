package dev.terncode.live

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import dev.terncode.store.UserStore
import dev.terncode.sync.ConnectMark
import dev.terncode.sync.outbox.OutboxStore

/** How the process before this one ended, in Android's words. */
internal object LastEnd {
    /** How one process ended: an [ApplicationExitInfo] reason, and when. */
    class End(val reason: Int, val at: Long)

    /** The last two ends, newest first. Null where Android does not say. Not on the main thread. */
    fun recent(context: Context): List<End>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return try {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 2)
                .map { End(it.reason, it.timestamp) }
        } catch (_: RuntimeException) {
            null
        }
    }

    /**
     * The process ended by itself twice in a row, close together. Once says nothing about the machine: any crash in the
     * app counts, and it is often one on the screen while the app connects as it comes to the front. A machine whose data
     * ends the process does it every time. Where Android does not say, it counts.
     */
    fun twice(ends: List<End>?): Boolean {
        if (ends == null) return true
        val last = ends.getOrNull(0) ?: return false
        val before = ends.getOrNull(1) ?: return false
        return wasItself(last.reason) && wasItself(before.reason) && last.at - before.at in 0..TWICE_WITHIN
    }

    private const val TWICE_WITHIN = 10 * 60_000L

    /** It ended by what it did. Not: the user or an installer ended it. What is not known counts as the former. */
    fun wasItself(reason: Int?): Boolean = reason == null || reason in OWN

    private val OWN = setOf(
        ApplicationExitInfo.REASON_UNKNOWN, ApplicationExitInfo.REASON_EXIT_SELF, ApplicationExitInfo.REASON_SIGNALED, ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
    )
}

/** What the machines keep in the user's file. [wasItself]: see [LastEnd]; asked only when there is a mark, and once. */
internal class MachineUser(private val store: UserStore, wasItself: () -> Boolean) {
    private val isOwnFault by lazy(wasItself)

    fun outbox(environmentId: String): OutboxStore = store.outbox(environmentId)

    fun mark(environmentId: String): ConnectMark = OwnFault(store.connectMark(environmentId)) { isOwnFault }
}

/** A mark that counts only if the process ended by itself: an update or a force-stop while it was connecting says nothing about the machine. */
internal class OwnFault(private val mark: ConnectMark, private val isOwnFault: () -> Boolean) : ConnectMark by mark {
    override val isSet: Boolean get() = mark.isSet && isOwnFault()
}
