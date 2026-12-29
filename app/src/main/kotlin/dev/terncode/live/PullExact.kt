// The exact lookup of a `#` number follows T3 Code apps/mobile/src/state/queries.ts (useComposerPullRequestSearch: `hasExact`,
// `composerPullRequests.detail`, the host from legacyThreadPullRequestKey) at 2fe9f932 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.calls.MachineCalls
import dev.terncode.calls.int
import dev.terncode.calls.value
import dev.terncode.calls.words
import java.net.URI
import java.util.Locale
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A `#42` that the first 200 of the project's list do not hold is asked for by its number. */
internal object PullExact {
    private const val MILLIS = 15_000L

    /**
     * The pull request of that number in the project's [repository], in the words of `pullRequests.detail`; null when [query] is
     * no positive number, the list has it already ([listed]), or the machine does not know it.
     */
    suspend fun ask(calls: MachineCalls, projectId: String, repository: String, query: String, listed: List<JsonElement>): JsonElement? {
        val number = query.toIntOrNull()?.takeIf { it > 0 } ?: return null
        if (listed.any { it.int("number") == number && it.words("repository").equals(repository, ignoreCase = true) }) return null
        return calls.ask("pullRequests.detail", buildJsonObject {
            put("projectId", projectId)
            put("repository", repository)
            put("number", number)
        }, MILLIS).value?.takeIf { it.int("number") == number }
    }

    /** The detail names no host: its address does. Only the host, as T3 keys it. */
    fun host(url: String): String = runCatching { URI(url).host?.lowercase(Locale.ROOT) }.getOrNull().orEmpty()
}
