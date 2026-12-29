// The first page of each machine's issues, shown at once after a new start and while the machine is away, ported from
// T3 Code packages/client-runtime/src/issueList.ts (groupIssues, `saved`) and src/state/issues.ts (issueListPersistence)
// at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.issues

import dev.terncode.calls.list
import dev.terncode.feature.pulls.PullCopies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What a machine said last, or what was kept of it ([saved]). [places]: the trackers it spoke for. */
internal class HeldIssues(val rows: List<IssueRow>, val saved: Boolean, val places: Set<String>)

internal fun placeOf(host: String, scope: String) = "$host $scope".lowercase()

/** The rows of one machine that show: a kept list can be weeks old, so it adds nothing to a tracker another machine answered for. */
internal fun Map<String, HeldIssues>.shown(environmentId: String): List<IssueRow> {
    val held = get(environmentId) ?: return emptyList()
    if (!held.saved) return held.rows
    val answered = values.filter { !it.saved }.flatMapTo(HashSet()) { it.places }
    return held.rows.filter { placeOf(it.key.scope.host, it.key.scope.scope) !in answered }
}

internal class IssueCopies(private val copies: PullCopies?) {
    private val disk = Dispatchers.IO.limitedParallelism(1)

    suspend fun read(environmentId: String, payload: JsonObject): HeldIssues? {
        val c = copies ?: return null
        val json = withContext(Dispatchers.IO) { c.read(nameOf(environmentId, payload)) } ?: return null
        return withContext(Dispatchers.Default) { HeldIssues(json.list("entries").map { rowOf(environmentId, it) }, true, emptySet()) }
    }

    fun write(scope: CoroutineScope, environmentId: String, payload: JsonObject, json: JsonElement) {
        val c = copies ?: return
        val o = json as? JsonObject ?: return
        // What the rows are made of; the cursors and errors are of that moment.
        scope.launch(disk) { c.write(nameOf(environmentId, payload), JsonObject(o.filterKeys { it == "entries" })) }
    }

    private fun nameOf(environmentId: String, payload: JsonObject) = "$environmentId\n$payload"
}
