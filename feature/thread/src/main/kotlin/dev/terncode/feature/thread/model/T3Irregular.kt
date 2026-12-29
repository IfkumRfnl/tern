// Ported from T3 Code packages/client-runtime/src/t3ToolSummary.ts at 2fe9f932 (the cases of `summarizeT3ToolCalls`
// whose count is not plain: threads read, waited on, sent to and created, attachments, pull requests linked, searched,
// opened and merged), MIT, see NOTICE.
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.model.T3Summaries.Outcome
import dev.terncode.feature.thread.model.T3Summaries.distinct
import dev.terncode.feature.thread.model.T3Summaries.number
import dev.terncode.feature.thread.model.T3Summaries.plural
import dev.terncode.feature.thread.model.T3Summaries.threadOf
import dev.terncode.feature.thread.model.T3Tools.text
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal object T3Irregular {
    private typealias Read = Triple<JsonObject?, JsonObject?, Outcome>

    /** [completed]: the answers of the calls that completed; [done]: there is one. */
    fun label(action: String, selected: List<Read>, completed: List<JsonObject?>, done: Boolean): String {
        val threads = selected.map { threadOf(it.first, it.second) }
        fun said(one: String, more: String, count: Int) = plural(count, if (done) one else tried(one), if (done) more else tried(more))
        return when (action) {
            "thread-read" -> if (threads.all { it != null }) said("Read %d thread", "Read %d threads", threads.toSet().size) else said("Read threads %d time", "Read threads %d times", selected.size)
            "thread-wait" -> if (threads.all { it != null }) said("Waited on %d thread", "Waited on %d threads", threads.toSet().size) else said("Waited on threads %d time", "Waited on threads %d times", selected.size)
            "thread-send" -> sent(selected, threads, done)
            "thread-create" -> created(completed, selected.size)
            "attachment-send" -> attachments(selected, threads, done)
            "link-pr" -> pulls(selected, "linkedCount")?.let { said("Linked %d pull request", "Linked %d pull requests", it) } ?: if (done) "Linked pull requests" else "Tried to link pull requests"
            "unlink-pr" -> pulls(selected, "unlinkedCount")?.let { said("Unlinked %d pull request", "Unlinked %d pull requests", it) } ?: if (done) "Unlinked pull requests" else "Tried to unlink pull requests"
            "search-repo-prs" -> if (selected.size == 1) (if (done) "Searched pull requests" else "Tried to search pull requests") else said("", "Searched pull requests %d times", selected.size)
            "create-pr" -> opened(selected, done)
            "merge-pr" -> merged(selected, done)
            else -> plural(selected.size, "Used %d tool", "Used %d tools")
        }
    }

    /** "Read %d thread" as "Tried to read %d thread". */
    private fun tried(done: String): String {
        val verb = done.substringBefore(' ')
        val base = BASES[verb] ?: verb.lowercase()
        return "Tried to $base ${done.substringAfter(' ')}"
    }

    private fun sent(selected: List<Read>, threads: List<String?>, done: Boolean): String {
        val messages = distinct(selected.map { it.second?.text("messageId") })
        val to = threads.toSet().size
        val pre = if (done) "Sent" else "Tried to send"
        return when {
            threads.any { it == null } -> plural(messages, "$pre %d message", "$pre %d messages")
            messages == to && messages > 1 -> plural(to, "$pre messages to %d thread", "$pre messages to %d threads")
            else -> plural(messages, "$pre %d message", "$pre %d messages") + plural(to, " to %d thread", " to %d threads")
        }
    }

    private fun created(completed: List<JsonObject?>, calls: Int): String {
        val ids = ArrayList<String>()
        val known = completed.isNotEmpty() && completed.all { output ->
            val created = (output?.get("threads") as? JsonArray)?.toList() ?: listOf(output)
            created.all { thread ->
                val record = thread as? JsonObject
                if (record?.text("status") == "rolled_back") return@all true
                record?.text("threadId")?.also { ids += it } != null
            }
        }
        return if (known) plural(ids.toSet().size, "Created %d thread", "Created %d threads") else plural(calls, "Requested thread creation %d time", "Requested thread creation %d times")
    }

    private fun attachments(selected: List<Read>, threads: List<String?>, done: Boolean): String {
        val messages = LinkedHashMap<String, Read>()
        selected.forEachIndexed { i, r -> messages[r.second?.text("messageId") ?: "call-$i"] = r }
        val lists = messages.values.map { it.first?.get("attachments") as? JsonArray }
        val count = lists.sumOf { it?.size ?: 0 }
        val known = lists.all { it != null && it.isNotEmpty() }
        val pre = if (done) "Sent" else "Tried to send"
        val to = if (threads.all { it != null }) plural(threads.toSet().size, " to %d thread", " to %d threads") else ""
        return if (known) plural(count, "$pre %d attachment", "$pre %d attachments") + to else "$pre attachments$to" + plural(selected.size, " %d time", " %d times")
    }

    /** `pullRequestCount`: one per single call, what a batch reports; null when a count was lost. */
    private fun pulls(selected: List<Read>, key: String): Int? {
        var count = 0
        for ((input, output) in selected) {
            val reported = output?.number(key)
            count += when {
                reported != null -> reported.toInt()
                input?.get("url") != null || input?.get("number") != null -> 1
                else -> return null
            }
        }
        return count
    }

    private fun opened(selected: List<Read>, done: Boolean): String {
        val existing = selected.count { (it.second?.get("created") as? JsonPrimitive)?.content == "false" }
        val opened = selected.size - existing
        return when {
            !done -> plural(selected.size, "Tried to open %d pull request", "Tried to open %d pull requests")
            opened == 0 -> plural(existing, "Found %d open pull request", "Found %d open pull requests")
            existing == 0 -> plural(opened, "Opened %d pull request", "Opened %d pull requests")
            else -> plural(opened, "Opened %d pull request", "Opened %d pull requests") + ", found $existing open"
        }
    }

    private fun merged(selected: List<Read>, done: Boolean): String {
        val queued = selected.count { (input, output) ->
            if (output?.get("state") == null) (input?.get("auto") as? JsonPrimitive)?.content == "true" else output.text("state") != "merged"
        }
        val merged = selected.size - queued
        return when {
            !done -> plural(selected.size, "Tried to merge %d pull request", "Tried to merge %d pull requests")
            merged == 0 -> plural(queued, "Queued %d pull request to merge", "Queued %d pull requests to merge")
            queued == 0 -> plural(merged, "Merged %d pull request", "Merged %d pull requests")
            else -> plural(merged, "Merged %d pull request", "Merged %d pull requests") + ", queued $queued"
        }
    }

    private val BASES = mapOf("Read" to "read", "Waited" to "wait", "Linked" to "link", "Unlinked" to "unlink", "Searched" to "search")
}
