// The words are those of T3 Code apps/mobile/src/features/threads/thread-list-v2-items.tsx at 2fe9f932 (#48707) (MIT, see
// NOTICE).
package dev.terncode.feature.inbox.model

import androidx.compose.runtime.Immutable

/** What a row says in place of its time, as T3's thread list does. */
enum class RowStatusKind(val words: String) {
    /** Its machine is not there while it works: T3's connection statuses. */
    Connecting("Connecting"),
    Reconnecting("Reconnecting"),
    Offline("Offline"),
    Approval("Approval"),
    Input("Input"),

    /** The agent waits for something only the user can do elsewhere, like a sign-in (T3 `action`). */
    NeedsYou("Needs you"),

    /** A guest has written and waits on the owner. */
    Request("Request"),

    /** Its workspace is being set up: T3's `preparing`. */
    SettingUp("Setting up"),
    Working("Working"),

    /** Working toward a goal. */
    Goal("Goal"),
    Waiting("Waiting"),
    Failed("Failed"),
    Limited("Limited"),

    /** A finished run the user has not seen. */
    Done("Done"),

    /** Back from a snooze and not visited since: T3's Woke chip. Its [RowStatus.since] is when it woke. */
    Woke("Woke"),
}

/** How the machine of a row is reached, as T3's `EnvironmentConnectionPhase` comes to a thread list. */
enum class LinkPhase { Connected, Connecting, Reconnecting, Offline }

/** [since]: when the timer after the words started; 0 for none. */
@Immutable
data class RowStatus(val kind: RowStatusKind, val since: Long = 0) {
    /** "Working 4m", "Approval": as it stands at [now]. */
    fun label(now: Long): String = if (since > 0 && kind != RowStatusKind.Woke) "${kind.words} ${workingDuration(now - since)}" else kind.words
}

/** `12s`, `5m`, `1h 7m`: T3 `formatWorkingDurationLabel` (client-runtime state/models.ts at 2fe9f932). */
fun workingDuration(ms: Long): String {
    val seconds = maxOf(0L, ms / 1000)
    if (seconds < 60) return "${seconds}s"
    val minutes = seconds / 60
    return if (minutes < 60) "${minutes}m" else "${minutes / 60}h ${minutes % 60}m"
}
