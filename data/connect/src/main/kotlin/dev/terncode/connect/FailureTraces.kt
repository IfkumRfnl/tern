package dev.terncode.connect

import java.util.concurrent.ConcurrentHashMap

/**
 * The trace id of each machine's last failed connection, as T3's diagnosis shows it ("Trace ID"), so that a report can name
 * the request. Only what [SafeName.trace] let through; kept in memory, never written down.
 */
object FailureTraces {
    private val last = ConcurrentHashMap<String, String>()

    /** The connection to [environmentId] failed with [failure]: its trace, or none, is the latest. */
    fun note(environmentId: String, failure: ConnectFailure) {
        val trace = failure.trace
        if (trace == null) last.remove(environmentId) else last[environmentId] = trace
    }

    fun of(environmentId: String): String? = last[environmentId]

    /** It is connected: an old failure says nothing any more. */
    fun clear(environmentId: String) {
        last.remove(environmentId)
    }
}
