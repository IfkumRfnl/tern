// Ported from T3 Code packages/client-runtime/src/workflows.ts (buildWorkflowTimeline, buildWorkflowFeed, workflowAgentSummary,
// workflowStepTime, workflowOneLine) at 678a906e. MIT, see NOTICE.
package dev.terncode.feature.workflows

import androidx.compose.runtime.Immutable
import dev.terncode.calls.asText
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** A run's steps as T3's flow reads them: beats, folded quick steps, and beats that ran side by side. */
@Immutable
sealed interface FlowRow

/** A step that took time or involved someone. [child]: the run it invoked and waited for. [parallel]: another ran at once. */
@Immutable
data class Beat(
    val kind: String, val name: String, val status: String, val attempts: Int, val detail: String, val result: JsonElement?, val said: String, val ahead: Int?,
    val startMs: Long, val endMs: Long, val threadId: String?, val child: Run?, val parallel: Boolean = false, val step: Step? = null,
) : FlowRow {
    val running: Boolean get() = status == "running"
    val quiet: Boolean get() = kind == "sleep" || kind == "wait" || kind == "queue"
}

/** Bookkeeping steps between two beats, one row. */
@Immutable
data class QuickSteps(val steps: List<Step>, val startMs: Long, val endMs: Long) : FlowRow

/** Beats under way at the same time. */
@Immutable
data class Together(val beats: List<Beat>) : FlowRow

private const val QUICK_STEP_MS = 1_000L

internal fun millis(at: String?): Long? = at?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

/**
 * T3 `buildWorkflowTimeline`: what took time is a beat, quick steps between two beats fold into one row, and an invoked
 * run takes the place of the two steps that started and awaited it.
 */
internal fun timeline(run: Run, steps: List<Step>, children: List<Run>, nowMs: Long): List<FlowRow> {
    val childByStep = children.filter { it.parent == run.id && it.parentStep.isNotEmpty() }.associateBy { it.parentStep }
    val startMs = millis(run.startedAt) ?: 0L
    val now = maxOf(nowMs, startMs, steps.maxOfOrNull { millis(it.endedAt ?: it.startedAt) ?: 0L } ?: 0L)
    val rows = ArrayList<FlowRow>()
    val beats = ArrayList<Beat>()
    var quick = ArrayList<Step>()
    fun flush() {
        if (quick.isEmpty()) return
        rows += QuickSteps(quick, millis(quick.first().startedAt) ?: startMs, millis(quick.last().endedAt ?: quick.last().startedAt) ?: startMs)
        quick = ArrayList()
    }
    for (s in steps) {
        if (s.kind == "step" && s.name.endsWith("/start") && s.name.removeSuffix("/start") in childByStep) continue
        val from = millis(s.startedAt) ?: startMs
        val to = if (s.endedAt == null) now else millis(s.endedAt) ?: now
        val child = if (s.kind == "wait") childByStep[s.name] else null
        val isBeat = (s.kind != "step" && s.kind != "queue") || s.status != "completed" || s.attempts > 1 || to - from >= QUICK_STEP_MS
        if (!isBeat) {
            quick += s
            continue
        }
        flush()
        val b = Beat(if (child == null) s.kind else "run", s.name, s.status, s.attempts, s.detail, s.result, s.said, s.ahead, from, maxOf(from, to), s.threadId, child, step = s)
        beats += b
        rows += b
    }
    flush()
    fun overlaps(a: Beat, b: Beat) = a !== b && a.startMs < openEnd(b) && b.startMs < openEnd(a)
    return rows.map { r -> if (r is Beat) r.copy(parallel = beats.any { overlaps(r, it) }) else r }
}

private fun openEnd(b: Beat) = if (b.running) Long.MAX_VALUE else b.endMs

/** T3 `buildWorkflowFeed`: beats that overlapped become one row. */
internal fun feed(timeline: List<FlowRow>): List<FlowRow> {
    val rows = ArrayList<FlowRow>()
    var together = ArrayList<Beat>()
    var until = 0L
    fun flush() {
        if (together.size == 1) rows += together[0] else if (together.size > 1) rows += Together(together)
        together = ArrayList()
    }
    for (r in timeline) {
        if (r !is Beat) {
            flush()
            rows += r
            continue
        }
        if (together.isNotEmpty() && r.parallel && r.startMs < until) {
            together += r
            until = maxOf(until, openEnd(r))
            continue
        }
        flush()
        together = arrayListOf(r)
        until = openEnd(r)
    }
    flush()
    return rows
}

/** A run's flow on the run's own clock (T3 `workflowRunFeedOf`). */
internal fun flowOf(run: Run, detail: RunDetail, children: List<Run>): List<FlowRow> =
    feed(timeline(run, detail.steps, children, millis(run.updatedAt) ?: 0L))

/** T3 `workflowStepTime`: 0.3s, 9.7s, 12s, then minutes. */
internal fun stepTime(ms: Long): String {
    if (ms < 9_950 && ms % 1000 != 0L) return "%.1fs".format(java.util.Locale.ROOT, maxOf(ms, 100) / 1000.0)
    val s = Math.round(ms / 1000.0)
    if (s < 60) return "${s}s"
    val m = s / 60
    if (m < 60) return if (s % 60 == 0L) "${m}m" else "${m}m ${s % 60}s"
    return if (m % 60 == 0L) "${m / 60}h" else "${m / 60}h ${m % 60}m"
}

@Immutable
data class Fact(val label: String, val value: String)

@Immutable
data class AgentSummary(val said: String?, val facts: List<Fact>)

/** T3 `workflowAgentSummary`: what an agent step says, and the short facts of its result. */
internal fun summaryOf(b: Beat): AgentSummary {
    val kept = b.said.trim()
    val r = b.result
    if (r is JsonPrimitive && r.isString) return AgentSummary(kept.ifEmpty { r.content.trim().ifEmpty { null } }, emptyList())
    if (r !is JsonObject) return AgentSummary(kept.ifEmpty { null }, emptyList())
    val prose = if (kept.isNotEmpty()) null else r.values.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }.filter { it.length >= 80 }.maxByOrNull { it.length }
    val facts = r.entries.mapNotNull { (k, v) -> factValue(v)?.let { Fact(words(k), it) } }.take(6)
    return AgentSummary(kept.ifEmpty { prose }, facts)
}

private fun words(key: String) = key.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replace(Regex("[_-]+"), " ").lowercase()

private fun factValue(v: JsonElement): String? = when {
    v is JsonNull -> null
    v is JsonPrimitive && v.isString -> v.content.trim().takeIf { it.isNotEmpty() && it.length <= 48 && '\n' !in it }
    v is JsonPrimitive -> v.booleanOrNull?.let { if (it) "yes" else "no" } ?: v.content
    v is JsonArray && v.size in 1..4 -> v.map { factValue(it) }.takeIf { p -> p.all { it != null } }?.joinToString(", ")?.takeIf { it.length <= 48 }
    else -> null
}

/** What a question was answered with, as T3 `workflowAnswer` reads it. */
internal data class Answered(val choice: String, val reason: String, val by: String)

internal fun answerOf(result: JsonElement?): Answered? {
    val o = result as? JsonObject ?: return null
    val choice = (o["choice"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return Answered(choice, o["reason"]?.asText?.trim().orEmpty(), o["answeredBy"]?.asText?.trim().orEmpty())
}

/** T3 `workflowWithdrawal`: who withdrew a question unanswered, and why. */
internal fun withdrawalOf(result: JsonElement?): Pair<String, String>? {
    val w = (result as? JsonObject)?.get("withdrawn") as? JsonObject ?: return null
    val by = (w["by"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
    return by to w["reason"]?.asText?.trim().orEmpty()
}

/**
 * T3 `workflowOneLine`, shortened: the first prose line of a reply (headings, tables and fenced code skipped), with list
 * marks, code ticks, emphasis and links read as words, cut after its first sentence.
 */
internal fun oneLine(text: String): String {
    var fence: String? = null
    var line: String? = null
    for (raw in text.lines()) {
        val c = raw.trimStart().trimStart('>', ' ').trimStart()
        val mark = Regex("^(`{3,}|~{3,})").find(c)?.value
        if (fence != null) {
            if (mark != null && mark.startsWith(fence)) fence = null
            continue
        }
        if (mark != null) {
            fence = mark
            continue
        }
        if (c.isBlank() || Regex("^#{1,6}(\\s|$)").containsMatchIn(c) || c.startsWith("|")) continue
        line = c.trim()
        break
    }
    val plain = (line ?: "")
        .replace(Regex("^([-*]|\\d+\\.)\\s+"), "")
        .replace(Regex("!?\\[([^\\]]*)]\\([^)]*\\)"), "$1")
        .replace(Regex("`+([^`]+)`+"), "$1")
        .replace(Regex("(\\*{1,3}|(?<![\\p{L}\\p{N}])_{1,2})(\\S(?:.*?\\S)?)\\1"), "$2")
    val end = Regex("[.!?](\\s|$)").find(plain)?.range?.first ?: return plain
    return plain.substring(0, end + 1)
}
