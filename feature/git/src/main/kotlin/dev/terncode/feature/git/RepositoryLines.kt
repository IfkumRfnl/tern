// After T3 Code apps/mobile/src/features/threads/git/ThreadRepositoryRows.tsx (repositoryRowDescription, RepositoryRow) and
// packages/client-runtime/src/state/threadRepositories.ts (repositorySectionSummary) at 678a906e. MIT, see NOTICE.
package dev.terncode.feature.git

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A repository row's line: "main · Clean", "main · 3 files · +12 −4", or why it is not known. */
internal fun repositoryLine(s: GitStatus?, trouble: String?): String = when {
    s == null -> trouble ?: "Checking status"
    !s.isRepo -> "Not a Git repository"
    else -> {
        val branch = s.branch ?: "Detached HEAD"
        val n = s.files.size
        if (n == 0) "$branch · Clean" else "$branch · $n ${if (n == 1) "file" else "files"} · +${s.added} −${s.removed}"
    }
}

/** The local status alone: a remote read for every listed repository would fetch on a timer (as T3). */
internal suspend fun localStatus(calls: MachineCalls, cwd: String): Pair<GitStatus?, String?> {
    val told = withTimeoutOrNull(15_000) {
        calls.follow("subscribeVcsStatus", buildJsonObject {
            put("cwd", cwd)
            put("includeRemote", false)
        }, again = false).firstOrNull { it is Told.Value || it is Told.Refused || it == Told.Lost }
    }
    return when (told) {
        is Told.Value -> GitStatus.after(null, told.value) to null
        is Told.Refused -> null to told.words
        else -> null to "Status unavailable"
    }
}
