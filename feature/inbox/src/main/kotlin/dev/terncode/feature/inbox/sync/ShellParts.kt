// `hold` is backgroundWorkHoldsCompletion of T3 Code packages/shared/src/orchestrationV2PendingBackgroundWork.ts at 58a4e59;
// `needsUser` its backgroundWorkNeedsUserAction and `needsUserAt` the newest wait of packages/client-runtime/src/state/models.ts
// (presentThreadShell) at 29426f3f6 (#51045) (MIT, see NOTICE).
package dev.terncode.feature.inbox.sync

import dev.terncode.feature.inbox.model.PullState
import dev.terncode.feature.inbox.model.RowOpens
import dev.terncode.feature.inbox.model.RowPull
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.ShellThread
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

// Nested values of a shell row. What cannot be read is as if it were not there.

private fun JsonElement?.text(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull

private fun RawJson?.list(): List<JsonElement> = if (this == null || text.length <= 2) emptyList() else (runCatching { parse() }.getOrNull() as? JsonArray).orEmpty()

/** T3 `LenientThreadOpens`: what cannot be read is as if it were not there. */
internal fun opensOf(raw: RawJson?): RowOpens? {
    val o = (if (raw == null || raw.text.length <= 2) null else runCatching { raw.parse() }.getOrNull()) as? JsonObject ?: return null
    fun number(key: String) = (o[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
    val score = number("score")?.takeIf { it >= 0 } ?: return null
    val at = number("scoredAt") ?: number("openedAt") ?: return null
    return RowOpens(score, at.toLong())
}

internal object BackgroundTasks {
    /** T3's row count of subagents still at work. */
    fun subagents(tasks: RawJson?): Int = tasks.list().count { it.text("kind") == "subagent" }

    /** Commands and monitors hold a thread only when the agent said that it waits for them. */
    fun hold(tasks: RawJson?): Boolean = tasks.list().any { task ->
        val awaited = ((task as? JsonObject)?.get("awaited") as? JsonPrimitive)?.booleanOrNull == true
        awaited || task.text("kind").let { it != null && it != "command" && it != "monitor" }
    }

    /** The agent waits on work only the user can finish, such as a sign-in link: the thread asks for input. */
    fun needsUser(tasks: RawJson?): Boolean = tasks.list().any(::marked)

    /** When the newest such wait was marked; 0: none, or none dated. */
    fun needsUserAt(tasks: RawJson?): Long = tasks.list().filter(::marked).maxOfOrNull { ShellRows.millis(it.text("needsUserActionAt")) } ?: 0

    private fun marked(task: JsonElement) = ((task as? JsonObject)?.get("needsUserAction") as? JsonPrimitive)?.booleanOrNull == true
}

/** What `pullRequests.summary` is asked with. */
data class PullRef(val projectId: String, val repository: String, val number: Int)

internal object PullRows {
    /** The one that [of] knows by its number alone. */
    fun unknown(t: ShellThread): PullRef? = fallback(t, t.pullRequests.list())?.let { PullRef(t.projectId, it.text("repository") ?: return null, it.number() ?: return null) }

    /** The last one that is open, else the last one. */
    fun of(t: ShellThread): RowPull? {
        val links = t.pullRequests.list()
        val all = links.filterNot(::isDismissed).mapNotNull(::pull)
        if (all.isEmpty()) return fallback(t, links)?.let { RowPull(it.number() ?: return null, PullState.Unknown) }
        return all.lastOrNull { it.state == PullState.Open || it.state == PullState.Draft } ?: all.lastOrNull()
    }

    fun keys(t: ShellThread): List<String> {
        val links = t.pullRequests.list()
        return links.filterNot(::isDismissed).ifEmpty { listOfNotNull(fallback(t, links)) }.mapNotNull(::key)
    }

    /** One the user took off the thread; it is kept only so that nothing brings it back. */
    private fun isDismissed(link: JsonElement) = (link as? JsonObject).text("source") == "stack-dismissed"

    /** With no link: the one linked the old way, else the branch's own (T3 `threadPullRequestsOf`), unless it was taken off. */
    private fun fallback(t: ShellThread, links: List<JsonElement>): JsonObject? {
        val own = listOf(t.linkedPullRequest, t.branchPullRequest).firstNotNullOfOrNull { raw -> runCatching { raw?.parse() as? JsonObject }.getOrNull() } ?: return null
        val gone = links.any { isDismissed(it) && it.number() == own.number() && (it as? JsonObject).text("repository").equals(own.text("repository"), ignoreCase = true) }
        return own.takeIf { !gone }
    }

    private fun key(link: JsonElement): String? {
        val o = link as? JsonObject ?: return null
        // The address alone names the host of the old kind.
        val host = o.text("host") ?: o.text("url")?.substringAfter("://")?.substringBefore('/')
        return "$host/${o.text("repository")}#${o.number() ?: return null}".lowercase()
    }

    private fun JsonElement.number(): Int? = ((this as? JsonObject)?.get("number") as? JsonPrimitive)?.intOrNull

    private fun pull(link: JsonElement): RowPull? {
        val number = link.number() ?: return null
        val snapshot = (link as? JsonObject)?.get("snapshot") as? JsonObject
        val isDraft = (snapshot?.get("isDraft") as? JsonPrimitive)?.booleanOrNull == true
        val state = when (snapshot.text("state")) {
            "merged" -> PullState.Merged
            "closed" -> PullState.Closed
            else -> if (isDraft) PullState.Draft else PullState.Open
        }
        return RowPull(number, state, snapshot.text("title").orEmpty())
    }
}

/** T3's issue badge: the one issue's key, else how many are linked; null with none. */
internal object IssueRows {
    fun of(issues: RawJson?): String? {
        val all = issues.list()
        return when (all.size) {
            0 -> null
            1 -> all[0].text("displayKey") ?: "1 issue"
            else -> "${all.size} issues"
        }
    }
}

/** Where the machine cut off its settled threads, and how many there are below it, sent or not (T3's `olderSettled`). */
class OlderSettled private constructor(val before: String, val beforeMillis: Long, val count: Int) {
    /** One of those that [count] counts: T3's `isOlderSettledThreadShell`. */
    fun holds(t: ShellThread): Boolean =
        t.settledOverride == "settled" && t.delegatedFrom == null && ShellRows.isListed(t) && ShellRows.millis(t.settledAt).let { it in 1 until beforeMillis }

    companion object {
        fun of(older: RawJson?): OlderSettled? {
            val all = older?.let { runCatching { it.parse() }.getOrNull() } as? JsonObject ?: return null
            val before = (all["before"] as? JsonPrimitive)?.contentOrNull ?: return null
            val count = (all["counts"] as? JsonArray).orEmpty().sumOf { ((it as? JsonObject)?.get("count") as? JsonPrimitive)?.intOrNull ?: 0 }
            return OlderSettled(before, ShellRows.millis(before), count)
        }
    }
}
