// The runs of workflows about a pull request or an issue on any machine that has workflows on, ported from T3 Code
// packages/client-runtime/src/state/server.ts (workflowRunsAboutEverywhere) at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.pulls

import androidx.compose.runtime.Immutable
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.list
import dev.terncode.calls.value
import dev.terncode.calls.words
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonObject

/** [machine] is named only where another one than the page's ran it. */
@Immutable
data class WorkRun(val environmentId: String, val id: String, val title: String, val status: String, val machine: String = "") {
    val about: String get() = if (machine.isEmpty()) status else "$status · $machine"
}

/** Runs are kept by what they are about and not by a project, so any machine's automation may have been at it. [own] comes first. */
suspend fun runsAbout(machines: List<MachineCalls>, own: MachineCalls, payload: JsonObject): List<WorkRun> = coroutineScope {
    (listOf(own) + machines.filter { it.environmentId != own.environmentId && it.online.value })
        .filter { it.config.value.at("settings").flag("workflowsEnabled") }
        .map { m ->
            async {
                m.ask("workflows.about", payload).value.list("runs").map { r ->
                    WorkRun(m.environmentId, r.words("runId"), r.words("title").ifEmpty { r.words("workflow") }, r.words("status"), if (m.environmentId == own.environmentId) "" else m.name)
                }
            }
        }.awaitAll().flatten()
}
