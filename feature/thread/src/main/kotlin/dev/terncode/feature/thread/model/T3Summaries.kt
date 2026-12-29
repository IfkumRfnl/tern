// Ported from T3 Code packages/client-runtime/src/t3ToolSummary.ts (`summarizeT3ToolCalls`, `t3ToolOutcomeLabel`,
// `countEntities`, `pullRequestCount`) at 2fe9f932, MIT, see NOTICE. The cases whose count is plain come from the
// generated T3ToolTable.SUMMARIES; the others are here.
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.model.T3Tools.text
import dev.terncode.protocol.model.DynamicToolItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** What a group of calls to one of T3's tools did, in a sentence: "Delegated 2 tasks", "Read 3 threads". */
internal object T3Summaries {
    enum class Outcome { Completed, Failed, Unfinished }

    class Call(val input: JsonObject?, val output: JsonElement?, val outcome: Outcome)

    class Said(val label: String, val failed: Int)

    private class Read(val input: JsonObject?, val output: JsonObject?, val outcome: Outcome)

    /** `summarizeT3ToolCalls` for the calls of one summary [action]. */
    fun summarize(action: String, calls: List<Call>): Said {
        val results = calls.map { call ->
            val result = T3Tools.resultOf(call.output)
            Read(inputOf(call.input), result.data, if (result.failed) Outcome.Failed else call.outcome)
        }
        val completed = results.filter { it.outcome == Outcome.Completed }
        var failed = results.count { it.outcome == Outcome.Failed }
        val done = completed.isNotEmpty()
        val selected = if (done) completed else results
        val plain = T3ToolTable.SUMMARIES[action]
        val label = when {
            plain != null -> plainLabel(plain, selected, done)
            action == "write-pr-guides" -> guides(selected, done).also { failed += it.failed }.label
            action == "ci-rerun" -> reruns(selected, done).also { failed += it.failed }.label
            else -> T3Irregular.label(action, selected.map { Triple(it.input, it.output, it.outcome) }, completed.map { it.output }, done)
        }
        return Said(label, failed)
    }

    /** `t3ToolOutcomeLabel`: the static past tense of a row is wrong when the call answered otherwise. */
    fun outcome(item: DynamicToolItem, words: T3Tools.Words, input: JsonObject?): String? {
        val action = words.summary
        if (action !in OUTCOMES) return null
        val output = T3Tools.resultOf(item.output?.let { runCatching { it.parse() }.getOrNull() }).data
        val contradicted = when (action) {
            "create-pr" -> output?.bool("created") == false
            "merge-pr" -> if (output?.get("state") == null) inputOf(input)?.bool("auto") == true else output.text("state") != "merged"
            "write-pr-guides" -> (output?.get("guides") as? JsonArray)?.any { (it as? JsonObject)?.text("outcome") == "failed" } == true
            else -> (output?.get("checks") as? JsonArray)?.let { checks -> checks.isEmpty() || checks.any { (it as? JsonObject)?.bool("rerun") != true } } == true
        }
        if (!contradicted) return null
        return summarize(action, listOf(Call(input, item.output?.let { runCatching { it.parse() }.getOrNull() }, Outcome.Completed))).label
    }

    private fun plainLabel(s: T3Tools.Summary, selected: List<Read>, done: Boolean): String {
        val count = when (val c = s.count) {
            T3Tools.Count.Calls -> selected.size
            T3Tools.Count.Threads -> distinct(selected.map { threadOf(it.input, it.output) })
            T3Tools.Count.Projects -> distinct(selected.map { it.output?.text("id") ?: it.output?.text("projectId") ?: it.input?.text("projectId") })
            T3Tools.Count.McpServers -> distinct(selected.map { r -> r.input?.text("name")?.let { "${r.input.text("environmentId").orEmpty()}\n${r.input.text("projectId").orEmpty()}\n$it" } })
            is T3Tools.Count.Ids -> distinct(selected.map { it.output?.text(c.key) ?: it.input?.text(c.key) })
        }
        if (count == 1 && s.once != null) return if (done) s.once.first else s.once.second
        return if (done) plural(count, s.doneOne, s.doneMore) else plural(count, s.triedOne, s.triedMore)
    }

    private fun guides(selected: List<Read>, done: Boolean): Said {
        val outcomes = selected.flatMap { r -> (r.output?.get("guides") as? JsonArray).orEmpty().map { (it as? JsonObject)?.text("outcome") } }
        val started = outcomes.count { it != "failed" }
        val failed = outcomes.size - started
        val count = selected.size
        val label = when {
            outcomes.isEmpty() && count == 1 -> if (done) "Started writing review guides" else "Tried to start writing review guides"
            outcomes.isEmpty() -> plural(count, if (done) "Started writing review guides %d time" else "Tried to start writing review guides %d time", if (done) "Started writing review guides %d times" else "Tried to start writing review guides %d times")
            started == 0 -> plural(failed, "Could not start %d review guide", "Could not start %d review guides")
            else -> plural(started, if (done) "Started %d review guide" else "Tried to start %d review guide", if (done) "Started %d review guides" else "Tried to start %d review guides") +
                if (failed > 0) ", $failed failed" else ""
        }
        return Said(label, failed)
    }

    private fun reruns(selected: List<Read>, done: Boolean): Said {
        val outcomes = selected.flatMap { r -> (r.output?.get("checks") as? JsonArray).orEmpty().map { (it as? JsonObject)?.bool("rerun") == true } }
        val rerun = outcomes.count { it }
        val refused = outcomes.size - rerun
        val label = when {
            !done -> plural(selected.size, "Tried to re-run CI %d time", "Tried to re-run CI %d times")
            outcomes.isEmpty() -> if (selected.any { it.output?.get("checks") is JsonArray }) "Found no failed checks to re-run" else plural(selected.size, "Re-ran CI %d time", "Re-ran CI %d times")
            rerun == 0 -> plural(refused, "Could not re-run %d check", "Could not re-run %d checks")
            refused == 0 -> plural(rerun, "Re-ran %d check", "Re-ran %d checks")
            else -> plural(rerun, "Re-ran %d check", "Re-ran %d checks") + ", $refused refused"
        }
        return Said(label, refused)
    }

    /** `readInput`: Cursor's old items keep the MCP envelope around the arguments. */
    private fun inputOf(input: JsonObject?): JsonObject? =
        if (input?.text("toolName") != null) input["args"] as? JsonObject else input

    internal fun threadOf(input: JsonObject?, output: JsonObject?): String? =
        output?.text("threadId") ?: (output?.get("thread") as? JsonObject)?.text("threadId") ?: input?.text("threadId")

    /** `countEntities`: the distinct ids, and each call without one. */
    internal fun distinct(ids: List<String?>): Int = ids.filterNotNull().toSet().size + ids.count { it == null }

    internal fun plural(count: Int, one: String, more: String) = (if (count == 1) one else more).replace("%d", count.toString())

    private fun JsonObject.bool(key: String) = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

    internal fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

    private val OUTCOMES = setOf("create-pr", "merge-pr", "write-pr-guides", "ci-rerun")
}
