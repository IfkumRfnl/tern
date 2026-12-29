package dev.terncode.feature.workflows

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.terncode.calls.Answer
import dev.terncode.calls.MachineCalls
import dev.terncode.calls.Told
import dev.terncode.calls.asText
import dev.terncode.calls.at
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.int
import dev.terncode.calls.items
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.trouble
import dev.terncode.calls.value
import dev.terncode.calls.words
import dev.terncode.design.page.Loaded
import dev.terncode.design.page.here
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Immutable
data class Subject(val kind: String, val key: String, val address: JsonElement?, val title: String, val url: String) {
    companion object {
        fun of(e: JsonElement?): Subject? = (e as? JsonObject)?.let { Subject(it.words("kind"), it.words("key"), it["address"], it.words("title"), it.words("url")) }
    }
}

/** Where a run is, as a list has it (T3 `WorkflowRunProgress`, #48989): steps done and failed, and the step started last. */
@Immutable
data class Progress(val done: Int, val failed: Int, val step: ProgressStep?) {
    companion object {
        fun of(e: JsonElement?): Progress? = (e as? JsonObject)?.let { p ->
            Progress(p.int("done"), p.int("failed"), (p["step"] as? JsonObject)?.let { ProgressStep(it.words("name"), it.words("kind"), it.words("status"), it.words("startedAt")) })
        }
    }
}

@Immutable
data class ProgressStep(val name: String, val kind: String, val status: String, val startedAt: String)

/** What waits on a person that the list leaves out (T3 `WorkflowRunsUnlisted`, #49050): the list holds only the newest such runs. */
@Immutable
data class Unlisted(val runs: Int, val questions: Int) {
    companion object {
        fun of(e: JsonElement?): Unlisted? = (e as? JsonObject)?.let { Unlisted(it.int("runs"), it.int("questions")) }
    }
}

/** [result]: in a list a long one is cut to its first line; the run read alone has all of it. [progress]: in lists only. */
@Immutable
data class Run(
    val environmentId: String, val id: String, val workflow: String, val title: String, val status: String, val detail: String, val parent: String?, val parentStep: String, val subject: Subject?,
    val startedAt: String, val endedAt: String?, val resumesAt: String?, val retired: Boolean, val result: JsonElement?, val updatedAt: String = startedAt, val progress: Progress? = null,
) {
    val isOver: Boolean get() = endedAt != null

    /**
     * What it is doing, in a few words: the step it is on while it works, else its state (T3 web `useWorkflowRunPhase`,
     * WorkflowRunProgress.tsx at 2fe9f932).
     */
    val phase: String
        get() = progress?.step?.takeIf { !isOver && status == "running" }?.name?.replace(Regex("[-_]"), " ") ?: words
    val words: String
        get() = when (status) {
            "running" -> "Working"
            "waiting" -> "Waiting"
            "paused" -> "Paused"
            "completed" -> "Done"
            "stopped" -> "Stopped"
            "skipped" -> "Skipped"
            "cancelled" -> "Cancelled"
            else -> status
        }

    companion object {
        fun of(environmentId: String, r: JsonElement) = Run(
            environmentId, r.words("runId"), r.words("workflow"), r.words("title").ifEmpty { r.words("workflow") }, r.words("status"), r.words("detail"), r.text("parentRunId"), r.words("parentStep"), Subject.of(r["subject"]),
            r.words("startedAt"), r.text("endedAt"), r.text("resumesAt"), r.flag("retired"), r["result"], r.text("updatedAt") ?: r.words("startedAt"), Progress.of(r["progress"]),
        )
    }
}

@Immutable
data class AskChoice(val value: String, val about: String, val needsReason: Boolean)

@Immutable
data class Ask(val environmentId: String, val runId: String, val name: String, val kind: String, val title: String, val body: String, val choices: List<AskChoice>, val links: List<Pair<String, String>>, val askedAt: String, val threadId: String?) {
    val key: String get() = "$environmentId/$runId/$name"

    companion object {
        fun of(environmentId: String, q: JsonElement): Ask {
            val r = q["request"]
            val details = r.list("choiceDetails")
            val choices = r.list("choices").mapNotNull { it.asText }.map { v -> details.firstOrNull { it.text("value") == v }.let { AskChoice(v, it.words("description"), it.flag("requireReason")) } }
            return Ask(
                environmentId, q.words("runId"), q.words("name"), q.words("kind"), r.words("title").ifBlank { q.words("name") }, r.at("data", "body").asText.orEmpty(), choices,
                r.list("links").mapNotNull { l -> (l.words("label") to l.words("url")).takeIf { it.first.isNotEmpty() && (it.second.startsWith("https://") || it.second.startsWith("http://")) } }, q.words("askedAt"), q["thread"].text("threadId"),
            )
        }
    }
}

@Immutable
data class Step(val name: String, val kind: String, val status: String, val attempts: Int, val detail: String, val threadId: String?, val said: String, val ahead: Int?, val startedAt: String, val endedAt: String?, val result: JsonElement?, val answer: String) {
    companion object {
        fun of(s: JsonElement) = Step(
            s.words("name"), s.words("kind"), s.words("status"), s.int("attempts"), s.words("detail"), s.text("threadId"), s.words("said"), s.long("ahead")?.toInt(), s.words("startedAt"), s.text("endedAt"), s["result"], answerOf(s["result"]),
        )

        /** What a question was answered with. */
        private fun answerOf(result: JsonElement?): String {
            val choice = result.text("choice") ?: return ""
            val by = result.words("answeredBy")
            return (if (by == "user") "You answered $choice" else if (by.isEmpty()) "Answered $choice" else "$by answered $choice") + result.words("reason").let { if (it.isEmpty()) "" else ": $it" }
        }
    }
}

@Immutable
data class Reference(val subject: Subject, val state: String, val steps: List<String>)

/**
 * [asks]: the questions it has open, for a run the list leaves out; empty from an older server. [children]: the runs it invoked,
 * also those the list leaves out (T3 583992c03); empty from an older server.
 */
@Immutable
data class RunDetail(val run: Run, val steps: List<Step>, val references: List<Reference>, val asks: List<Ask> = emptyList(), val children: List<Run> = emptyList()) {
    companion object {
        fun of(environmentId: String, json: JsonElement) = RunDetail(
            Run.of(environmentId, json["run"] ?: JsonObject(emptyMap())), json.list("steps").map { Step.of(it) },
            json.list("references").mapNotNull { r -> Subject.of(r)?.let { s -> Reference(s, r.words("state"), r.list("steps").mapNotNull { it.asText }) } },
            json.list("questions").map { Ask.of(environmentId, it) },
            json.list("children").map { Run.of(environmentId, it) },
        )
    }
}

/**
 * The lists of one machine, as its updates change them (T3 `applyWorkflowRunsUpdate`, contracts workflow.ts at 2fe9f932).
 * The list is never all there is: [unlisted] counts what waits on a person and was left out; absent when nothing was.
 */
@Immutable
internal data class RunLists(
    val environmentId: String, val runs: List<Run> = emptyList(), val asks: List<Ask> = emptyList(), val triggers: Map<String, List<String>> = emptyMap(), val problem: String = "",
    val unlisted: Unlisted? = null, val kinds: Map<String, List<Pair<String, String>>> = emptyMap(),
) {
    fun after(u: JsonElement): RunLists {
        if (u.text("_tag") != "changed") return RunLists(
            environmentId, u.list("runs").map { Run.of(environmentId, it) }.sortedByDescending { it.startedAt }, ordered(u.list("questions").map { Ask.of(environmentId, it) }),
            u.list("workflows").associate { w -> w.words("name") to w.list("triggers").mapNotNull { it.asText } }, u["definition"].words("problem"), Unlisted.of(u["unlisted"]),
            u.list("workflows").associate { w -> w.words("name") to w.list("asks").map { it.words("kind") to it.words("label") }.filter { it.first.isNotEmpty() } },
        )
        val changed = u.list("runs").map { Run.of(environmentId, it) }
        val gone = u.list("removed").mapNotNullTo(HashSet()) { it.asText } + changed.map { it.id }
        val asked = u.list("questions").map { Ask.of(environmentId, it) }
        val closed = u.list("closed").mapTo(HashSet()) { "$environmentId/${it.words("runId")}/${it.words("name")}" } + asked.map { it.key }
        return copy(
            runs = (changed + runs.filter { it.id !in gone }).sortedByDescending { it.startedAt }, asks = ordered(asks.filter { it.key !in closed } + asked), unlisted = Unlisted.of(u["unlisted"]),
        )
    }

    // As the server orders them, so a question added later sits where a whole list puts it.
    private fun ordered(asks: List<Ask>) = asks.sortedWith(compareBy({ it.askedAt }, { it.runId }, { it.name }))
}

enum class RunTab(val title: String) { Needs("Needs you"), Running("Running"), All("All") }

/** A kind of open question, as T3 `workflowQuestionKinds` counts it. [kind] "" is Other: asked with none, or one its workflow does not declare. */
@Immutable
data class AskKind(val kind: String, val label: String, val count: Int)

/** The workflow runs of all machines. Main thread. */
@Stable
/** [kept]: the kind of question it was last narrowed to; [keep] hears of another. */
class WorkflowsModel(private val scope: CoroutineScope, private val machines: () -> List<MachineCalls>, private val tell: (String) -> Unit, kept: String? = null, private val keep: (String?) -> Unit = {}) {
    private val lists = mutableStateMapOf<String, RunLists>()
    private val troubles = mutableStateMapOf<String, String>()
    private var watching: Job? = null
    val isKnown: Boolean get() = lists.isNotEmpty() || troubles.isNotEmpty()
    val trouble: String get() = troubles.values.distinct().joinToString("\n")
    val problems: List<String> get() = lists.values.mapNotNull { it.problem.ifEmpty { null } }
    var tab by mutableStateOf<RunTab?>(null)
    val asks: List<Ask> get() = lists.values.flatMap { it.asks }.sortedBy { it.askedAt }
    val runs: List<Run> get() = lists.values.flatMap { it.runs }.sortedByDescending { it.startedAt }

    /** Where somebody has to do something: an open question, or a run that paused. */
    val needs: List<Run> get() = runs.filter { r -> r.status == "paused" || asks.any { it.runId == r.id && it.environmentId == r.environmentId } }

    /** What the lists leave out of [needs] and [asks]: they hold only the newest; never take them for all there is. */
    val unlisted: Unlisted? get() = lists.values.mapNotNull { it.unlisted }.takeIf { it.isNotEmpty() }?.let { u -> Unlisted(u.sumOf { it.runs }, u.sumOf { it.questions }) }

    /** How many runs wait on a person, those left out of the list too. */
    val needsCount: Int get() = needs.size + (unlisted?.runs ?: 0)
    val running: List<Run> get() = runs.filter { !it.isOver && it.parent == null }

    /** Runs on their own; those that another one started are in its page. */
    val top: List<Run> get() = runs.filter { r -> r.parent == null || runs.none { it.id == r.parent } }

    /** T3 `listedWorkflowRuns`: a run its workflow skipped as not its to do is hidden unless asked for; one another run invoked stays. */
    var showSkipped by mutableStateOf(false)

    /** The kind of question Needs you is narrowed to; null for all. Kept when its last question is answered, so it can be undone. */
    var kind by mutableStateOf(kept)
        private set

    /** The tab stays too: answering the kind's last question does not move the list on. */
    fun narrow(to: String?) {
        tab = RunTab.Needs
        kind = to
        keep(to)
    }

    /** The kind a question is listed under: its own when its run's workflow declares it, else Other (""). */
    fun kindOf(a: Ask): String {
        val r = find(a.environmentId, a.runId)
        val declared = r?.let { lists[a.environmentId]?.kinds?.get(it.workflow) }.orEmpty()
        return if (a.kind.isNotEmpty() && declared.any { it.first == a.kind }) a.kind else ""
    }

    /** T3 `workflowQuestionKinds`: declared kinds in declared order, then Other; empty when none is declared and none picked. */
    val kinds: List<AskKind>
        get() {
            val counts = LinkedHashMap<String, Int>()
            for (a in asks) kindOf(a).let { counts[it] = (counts[it] ?: 0) + 1 }
            val labels = LinkedHashMap<String, String>()
            for (l in lists.values) for (ks in l.kinds.values) for ((k, label) in ks) labels.putIfAbsent(k, label)
            kind?.let { counts.putIfAbsent(it, 0) }
            val other = counts.remove("")
            if (counts.isEmpty() && kind == null) return emptyList()
            val order = LinkedHashSet(labels.keys + counts.keys)
            return order.mapNotNull { k -> counts[k]?.let { AskKind(k, labels[k] ?: k, it) } } + listOfNotNull(other?.let { AskKind("", "Other", it) })
        }

    /** Changes when anything does: an open page reads its run again. */
    var version by mutableIntStateOf(0)
        private set

    fun shown() {
        if (watching?.isActive == true) return
        watching = scope.launch {
            for (m in machines()) launch {
                m.follow("workflows.subscribe", buildJsonObject { put("changes", true) }).collect { t ->
                    when (t) {
                        is Told.Value -> {
                            lists[m.environmentId] = (lists[m.environmentId] ?: RunLists(m.environmentId)).after(t.value)
                            troubles.remove(m.environmentId)
                            version++
                        }
                        is Told.Refused -> troubles[m.environmentId] = "${m.name}: ${t.words}"
                        Told.Lost -> if (m.environmentId !in lists) troubles[m.environmentId] = "${m.name} is not there"
                        else -> Unit
                    }
                }
            }
        }
    }

    fun rest() {
        watching?.cancel()
        watching = null
    }

    internal fun take(l: RunLists) {
        lists[l.environmentId] = l
    }

    fun find(environmentId: String, id: String): Run? = lists[environmentId]?.runs?.firstOrNull { it.id == id }
    fun children(r: Run): List<Run> = runs.filter { it.environmentId == r.environmentId && it.parent == r.id }.reversed()

    /** T3 `workflowRunChildren`: the run read alone reaches past the list's window; the list's copies are live. */
    fun children(r: Run, read: RunDetail?): List<Run> {
        val all = LinkedHashMap<String, Run>()
        if (read != null && read.run.id == r.id && read.run.environmentId == r.environmentId) for (c in read.children) all[c.id] = c
        for (c in children(r)) all[c.id] = c
        return all.values.toList()
    }
    fun asksOf(r: Run): List<Ask> = asks.filter { it.environmentId == r.environmentId && it.runId == r.id }

    /** A run's open questions: from the list, else, for a run it leaves out, from the run read alone (T3 `withWorkflowRun`). */
    fun asksOf(r: Run, read: RunDetail?): List<Ask> = if (find(r.environmentId, r.id) != null || read == null || read.run.id != r.id) asksOf(r) else read.asks
    fun triggers(r: Run): List<String> = lists[r.environmentId]?.triggers?.get(r.workflow).orEmpty()

    fun answer(a: Ask, choice: String, reason: String) = order(a.environmentId, "workflows.answer") {
        put("runId", JsonPrimitive(a.runId))
        put("name", JsonPrimitive(a.name))
        put("choice", JsonPrimitive(choice))
        if (reason.isNotBlank()) put("reason", JsonPrimitive(reason.trim()))
    }

    fun resume(r: Run) = order(r.environmentId, "workflows.resume") { put("runId", JsonPrimitive(r.id)) }
    fun cancel(r: Run) = order(r.environmentId, "workflows.cancel") { put("runId", JsonPrimitive(r.id)) }

    private fun order(environmentId: String, method: String, body: MutableMap<String, JsonElement>.() -> Unit) {
        val m = machines().firstOrNull { it.environmentId == environmentId } ?: return
        scope.launch { m.ask(method, JsonObject(HashMap<String, JsonElement>().apply(body)), 60_000).trouble(m.name)?.let(tell) }
    }
}

/** One run with its steps; read again when the lists change. */
@Stable
class RunModel(private val calls: MachineCalls, private val id: String, main: CoroutineContext = Dispatchers.Main.immediate) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + main)
    var detail by mutableStateOf<Loaded<RunDetail>>(Loaded.Waiting)
        private set
    private var reading: Job? = null

    fun load(wait: Long = 0) {
        reading?.cancel()
        reading = scope.launch {
            if (wait > 0) delay(wait)
            val answer = calls.ask("workflows.get", buildJsonObject { put("runId", id) }, 30_000)
            val json = answer.value
            if (json != null) detail = Loaded.Here(RunDetail.of(calls.environmentId, json))
            else if (detail.here == null && answer !is Answer.Given) detail = Loaded.Failed(answer.trouble(calls.name).orEmpty())
        }
    }

    override fun close() = scope.cancel()
}

/** A result in lines of words, as far as it has any. */
internal fun lines(e: JsonElement?, most: Int = 12): List<String> = when (e) {
    null, kotlinx.serialization.json.JsonNull -> emptyList()
    is JsonPrimitive -> e.content.lines().take(most)
    is JsonObject -> e.entries.take(most).mapNotNull { (k, v) -> (v as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.let { "$k: ${it.content}" } ?: if (v.items.isNotEmpty()) "$k: ${v.items.size}" else null }
    else -> e.items.take(most).mapNotNull { it.asText }
}
