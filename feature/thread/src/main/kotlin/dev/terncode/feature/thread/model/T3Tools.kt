// The rules are ported from T3 Code packages/shared/src/t3McpToolPresentation.ts (`resolveT3McpToolDefinition`,
// `resolveT3McpSummaryAction`), packages/client-runtime/src/work-log/presentation.ts (`resolveT3McpToolPresentation`)
// and packages/client-runtime/src/t3ToolSummary.ts (`readResult`, `t3ToolResultIndicatesFailure`) at bd8b92385, MIT,
// see NOTICE. The tables are generated into T3ToolTable.kt.
package dev.terncode.feature.thread.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * T3's own tools in words, as T3 shows them: "Listed linked environments" for `mcp__t3-code__t3_environment_links`,
 * "Failed to link PR #38" for a link that failed. A tool missing from the table keeps its title.
 */
internal object T3Tools {
    /** What became of a call: T3's `toolLifecycleStatus` as far as a row says it. */
    enum class Status { InProgress, Completed, Failed, Declined, Stopped }

    /** "List", "Listing", "Listed", "linked environments"; [summary] is T3's summary action, [icon] its row icon. */
    class Words(val action: String, val running: String, val done: String, val detail: String, val summary: String, val icon: String) {
        fun line(live: Boolean) = line(if (live) Status.InProgress else Status.Completed)

        /** The row's sentence. [pull]: "PR #38" in place of the detail, where the call names one. */
        fun line(status: Status, pull: String? = null): String {
            val verb = when (status) {
                Status.InProgress -> running
                Status.Completed -> done
                Status.Failed -> "Failed to ${lower(action)}"
                Status.Declined -> "Declined to ${lower(action)}"
                Status.Stopped -> "Stopped ${lower(running)}"
            }
            return "$verb ${if (pull != null && summary in PULL_ACTIONS) pull else detail}"
        }

        private fun lower(s: String) = s.replaceFirstChar { it.lowercaseChar() }
    }

    /** How a summary counts its calls: each call, or the distinct things they name. */
    sealed interface Count {
        data object Calls : Count
        data object Threads : Count
        data object Projects : Count
        data object McpServers : Count
        data class Ids(val key: String) : Count
    }

    /** The sentences of a group of calls: done and tried, for one and more; [once] stands for exactly one call. */
    class Summary(val count: Count, val doneOne: String, val doneMore: String, val triedOne: String, val triedMore: String, val once: Pair<String, String>?)

    /** The words of a call, or null when it is not one of T3's tools. [input] picks the action of a tool that has several. */
    fun wordsOf(toolName: String?, input: JsonObject?): Words? {
        val name = toolName?.let(::nameOf) ?: return null
        val words = T3ToolTable.TOOLS[name] ?: return null
        if (name == "pull_request_list") {
            val query = input?.text("query") ?: (input?.get("args") as? JsonObject)?.text("query")
            if (query != null) return T3ToolTable.PULL_REQUEST_SEARCH
        }
        if (name == "t3_mcp_server_update" && input?.get("server") is JsonNull) return T3ToolTable.MCP_SERVER_REMOVE
        // Asked without a model, it only tells the settings.
        if (name == "t3_thread_configure" && input != null && "modelSelection" !in input && (input["args"] as? JsonObject)?.contains("modelSelection") != true) {
            return T3ToolTable.TOOLS["t3_thread_configuration"]
        }
        val action = input?.text("action") ?: return words
        val acting = when (name) {
            "preview_act" -> "preview_$action"
            "t3_queue" -> "t3_queue_$action"
            "t3_pending_request" -> "t3_pending_request_$action"
            "t3_thread_transfer" -> when (action) {
                "fork" -> "t3_thread_fork"
                "merge_back" -> "t3_thread_merge_back"
                "status" -> "t3_thread_transfers"
                else -> null
            }
            else -> null
        }
        return acting?.let { T3ToolTable.TOOLS[it] } ?: words
    }

    /** `resolveT3McpSummaryAction`: a few tools sum up by what a call sets. */
    fun summaryOf(toolName: String?, input: JsonObject?): String? {
        val words = wordsOf(toolName, input) ?: return null
        if (input == null) return words.summary
        return when (toolName?.let(::nameOf)) {
            "schedule_task" -> if ("scheduledTaskId" in input) "schedule-update" else "schedule-create"
            else -> words.summary
        }
    }

    /** "PR #38" or "MR !7" of a call that names one by its link or number. */
    fun pullOf(input: JsonObject?): String? {
        input ?: return null
        val url = input.text("url")
        if (url != null) {
            GITLAB_MR.find(url)?.let { return "MR !${it.groupValues[1]}" }
            PULL_URL.find(url)?.let { return "PR #${it.groupValues[1]}" }
        }
        val number = (input["number"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        return if (number != null && number > 0) "PR #$number" else null
    }

    /** `readResult`: what a call answered, out of the MCP blocks around it, and whether it says it failed. */
    class Result(val data: JsonObject?, val failed: Boolean)

    fun resultOf(value: JsonElement?, depth: Int = 0): Result {
        if (value == null || depth > DEPTH) return Result(null, false)
        return when (value) {
            is JsonPrimitive -> if (!value.isString || value.content.length > LONGEST_RESULT) Result(null, false) else parsed(value.content, depth)
            is JsonArray -> blocks(value, depth)
            is JsonObject -> {
                val failed = value.flag("isError") || value.flag("is_error") || value.text("_tag")?.let { FAILED_TAG.containsMatchIn(it) } == true ||
                    (value["error"] != null && value["error"] !is JsonNull)
                val content = value["structuredContent"] ?: value["content"]
                if (content == null) return Result(value, failed)
                val inner = resultOf(content, depth + 1)
                Result(inner.data, failed || inner.failed)
            }
        }
    }

    private fun parsed(text: String, depth: Int): Result = try {
        resultOf(Json.parseToJsonElement(text), depth + 1)
    } catch (_: IllegalArgumentException) {
        Result(null, false)
    }

    private fun blocks(value: JsonArray, depth: Int): Result {
        var data: JsonObject? = null
        var failed = false
        for (block in value.take(BLOCKS)) {
            val record = block as? JsonObject
            val text = record?.get("text") ?: (record?.get("content") as? JsonObject)?.get("text")
            val result = resultOf((text as? JsonObject)?.get("text") ?: text, depth + 1)
            if (data == null) data = result.data
            failed = failed || result.failed
        }
        return Result(data, failed)
    }

    /** The tool's own name in what a provider calls it: `mcp__t3-code__x`, `t3-code.x`, `t3_code__x`, or `x` itself. */
    internal fun nameOf(raw: String): String? {
        if (raw.length > LONGEST) return null
        val label = DONE.replace(raw, "").trim()
        MCP.matchEntire(label)?.let { m -> return if (m.groupValues[1].lowercase() in SERVERS) m.groupValues[2] else null }
        NAMESPACE.matchEntire(label)?.let { return it.groupValues[2] }
        val candidate = PREFIXED.matchEntire(label)?.groupValues?.get(1) ?: label
        if (candidate in T3ToolTable.TOOLS) return candidate
        if (!label.startsWith("t3-code-", ignoreCase = true)) return null
        return T3ToolTable.TOOLS.keys.filter { label.endsWith("_$it") }.maxByOrNull { it.length }
    }

    internal fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.let { !it.isString && it.contentOrNull == "true" } == true

    private val PULL_ACTIONS = setOf("link-pr", "unlink-pr", "watch-pr", "unwatch-pr")
    private val GITLAB_MR = Regex("""/-/merge_requests/(\d+)(?:[/?#]|$)""")
    private val PULL_URL = Regex("""/(?:pull|pulls|pull-requests|pullrequest)/(\d+)(?:[/?#]|$)""")
    private val FAILED_TAG = Regex("(?:Error|Failure)$")
    private const val LONGEST = 256
    private const val LONGEST_RESULT = 1 shl 20
    private const val DEPTH = 4
    private const val BLOCKS = 32
    private val DONE = Regex("""\s+(?:complete|completed)\s*$""", RegexOption.IGNORE_CASE)
    private val MCP = Regex("""mcp__(.+?)__(.+)""", RegexOption.IGNORE_CASE)
    private val NAMESPACE = Regex("""(t3[-_]code[-_]direct|t3-code|t3_code|t3code)(?:[.:/]|\s*·\s*)(.+)""", RegexOption.IGNORE_CASE)
    private val PREFIXED = Regex("""(?:mcp[-_]{1,2})?t3[-_ ]?code(?:__|[-_.:/ ])(.+)""", RegexOption.IGNORE_CASE)
    private val SERVERS = setOf("t3-code", "t3_code", "t3code", "t3-code-direct", "t3_code_direct")
}
