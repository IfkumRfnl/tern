// A workflow's members and phases are ported from T3 Code packages/client-runtime/src/state/subagentRuntime.ts
// (workflowMembersToRuntime, deriveWorkflowGroups, workflowOpeningHeadline, isWorkflowScriptMessage) and
// apps/mobile/src/features/threads/threadAgentsPresentation.ts (workflowRail, nextWorkflowSelection) at 678a906e
// (MIT, see NOTICE).
package dev.terncode.feature.thread.model

import androidx.compose.runtime.Immutable
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.Subagent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** One agent of a workflow. [childThreadId] opens its thread. */
@Immutable
data class WorkflowMember(
    val index: Int,
    val title: String,
    val status: ItemStatus,
    val model: String?,
    val effort: String?,
    val childThreadId: String?,
    val phaseIndex: Int?,
    val phaseTitle: String?,
    val detail: String?,
    val failed: Boolean,
)

enum class RailTone { Working, Completed, Failed, Stopped, Queued }

/** A phase of a workflow, or its agents outside any phase ([key] "unphased"). [done]: those that completed. */
@Immutable
data class WorkflowPhase(val key: String, val title: String, val members: List<WorkflowMember>, val settled: Int, val done: Int, val tone: RailTone)

/** A workflow as the agents sheet and its opening show it. [label]: its name, else the coordinator's title. */
@Immutable
data class WorkflowGroup(val name: String?, val label: String, val phases: List<WorkflowPhase>) {
    val members: List<WorkflowMember> get() = phases.flatMap { it.members }

    /** T3's nextWorkflowSelection: the phase at work, else one that failed, else the last with agents. */
    fun next(selected: String?, tapped: String? = null): String? {
        val open = selected?.takeIf { s -> phases.any { it.key == s } }
        if (tapped != null) return if (tapped == open) null else tapped
        if (open != null) return null
        val filled = phases.filter { it.members.isNotEmpty() }
        return (filled.firstOrNull { it.tone == RailTone.Working } ?: filled.firstOrNull { it.tone == RailTone.Failed } ?: filled.lastOrNull())?.key
    }

    /** "3 agents · 1 working · 2 done": workflowOpeningHeadline's count. Null without agents. */
    fun agents(): String? {
        val all = members
        if (all.isEmpty()) return null
        val counts = linkedMapOf("working" to 0, "done" to 0, "failed" to 0, "stopped" to 0)
        for (m in all) {
            val k = when (m.status) {
                ItemStatus.Completed -> "done"
                ItemStatus.Failed -> "failed"
                ItemStatus.Cancelled, ItemStatus.Interrupted -> "stopped"
                else -> "working"
            }
            counts[k] = counts.getValue(k) + 1
        }
        return (listOf("${all.size} ${if (all.size == 1) "agent" else "agents"}") + counts.filter { it.value > 0 }.map { "${it.value} ${it.key}" }).joinToString(" · ")
    }
}

object Workflows {
    /** The group of a coordinator record; null for a subagent that runs no workflow. */
    fun group(coordinator: Subagent): WorkflowGroup? {
        val raw = coordinator.workflow ?: return null
        val w = runCatching { raw.parse() }.getOrNull() as? JsonObject ?: return null
        val name = w.text("name")
        val label = name ?: Agents.titleOf(coordinator.title, coordinator.prompt)
        val over = coordinator.status in TERMINAL
        val members = (w["agents"] as? JsonArray).orEmpty().mapNotNull { a -> member(a as? JsonObject ?: return@mapNotNull null, coordinator.status.takeIf { over }) }
        val titles = sortedMapOf<Int, String>()
        for (m in members) if (m.phaseIndex != null) titles[m.phaseIndex] = m.phaseTitle ?: titles[m.phaseIndex] ?: "Phase ${m.phaseIndex + 1}"
        for (p in (w["phases"] as? JsonArray).orEmpty()) {
            val o = p as? JsonObject ?: continue
            val i = (o["index"] as? JsonPrimitive)?.intOrNull ?: continue
            o.text("title")?.let { titles[i] = it }
        }
        val phases = titles.map { (i, title) -> phase(i.toString(), title, members.filter { it.phaseIndex == i }.sortedBy { it.index }) }.toMutableList()
        val loose = members.filter { it.phaseIndex == null }.sortedBy { it.index }
        if (loose.isNotEmpty()) phases += phase("unphased", if (phases.isEmpty()) "Agents" else "Other", loose)
        return WorkflowGroup(name, label, phases)
    }

    /** A queued or running member of a workflow that ended has ended as it did. */
    private fun member(a: JsonObject, ended: ItemStatus?): WorkflowMember? {
        val index = (a["index"] as? JsonPrimitive)?.intOrNull ?: return null
        val state = when (a.text("state")) {
            "queued" -> ItemStatus.Pending
            "running" -> ItemStatus.Running
            "completed" -> ItemStatus.Completed
            "failed" -> ItemStatus.Failed
            else -> ItemStatus.Unknown
        }
        val status = if ((state == ItemStatus.Pending || state == ItemStatus.Running) && ended != null) ended else state
        val failed = status == ItemStatus.Failed
        val result = a.text("result")
        return WorkflowMember(
            index, a.text("label") ?: "Agent $index", status, a.text("model"), a.text("effort"), a.text("childThreadId"),
            (a["phaseIndex"] as? JsonPrimitive)?.intOrNull, a.text("phaseTitle"),
            // A failed one shows its error, as T3's workflowMemberDetail.
            if (failed) Agents.detailOf(true, result, null) else Agents.detailOf(status in TERMINAL, result, a.text("prompt")),
            failed,
        )
    }

    private fun phase(key: String, title: String, members: List<WorkflowMember>) = WorkflowPhase(
        key, title, members, members.count { it.status in TERMINAL }, members.count { it.status == ItemStatus.Completed }, toneOf(members),
    )

    /** T3's railTone. */
    private fun toneOf(members: List<WorkflowMember>): RailTone = when {
        members.all { it.status == ItemStatus.Pending } -> RailTone.Queued
        members.any { TurnAgents.isActive(it.status) || it.status == ItemStatus.Idle } -> RailTone.Working
        members.any { it.status == ItemStatus.Failed } -> RailTone.Failed
        members.all { it.status == ItemStatus.Completed } -> RailTone.Completed
        else -> RailTone.Stopped
    }

    /**
     * T3's "Workflow started" block (thread-workflow-opening.tsx) in place of the script a workflow's thread opens with. The
     * coordinator's record is on the parent thread, which is not read here: its name and what it does come from the
     * script's own `meta`, as the provider takes them from there.
     */
    fun opening(script: String): String {
        val meta = META.find(script)?.value.orEmpty()
        val name = metaText(meta, "name")
        val about = metaText(meta, "description")?.takeIf { it != name }
        val code = script.trimEnd()
        val lines = code.lines()
        val fence = "`".repeat(maxOf(3, (TICKS.findAll(code).maxOfOrNull { it.value.length } ?: 0) + 1))
        val nl = "\n"
        return buildString {
            append("**Workflow started**").append(nl).append(nl).append("### ").append(name ?: "Workflow").append(nl).append(nl)
            about?.let { append(it).append(nl).append(nl) }
            append(fence).append("js").append(nl).append(lines.take(FOLDED).joinToString(nl)).append(nl).append(fence).append(nl)
            if (lines.size > FOLDED) {
                append(nl).append("<details><summary>Show full script</summary>").append(nl).append(nl)
                append(fence).append("js").append(nl).append(code).append(nl).append(fence).append(nl).append(nl).append("</details>").append(nl)
            }
        }
    }

    private fun metaText(meta: String, key: String): String? =
        Regex("\\b" + key + "\\s*:\\s*(['\"`])((?:\\\\.|(?!\\1).)*)\\1").find(meta)?.groupValues?.get(2)?.trim()?.takeIf { it.isNotEmpty() }

    /** T3's WORKFLOW_SCRIPT_START: a script opens with its `meta` export, after any comments. */
    fun isScript(text: String): Boolean = SCRIPT.containsMatchIn(text)

    private fun JsonElement.text(key: String): String? = ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private const val FOLDED = 10
    private val TICKS = Regex("`+")
    private val META = Regex("export\\s+const\\s+meta\\s*=\\s*\\{[^}]*\\}")
    private val TERMINAL = setOf(ItemStatus.Completed, ItemStatus.Failed, ItemStatus.Cancelled, ItemStatus.Interrupted)
    private val SCRIPT = Regex("^\\s*(?:(?://[^\\r\\n\\u2028\\u2029]*(?:[\\r\\n\\u2028\\u2029]|$)|/\\*(?:[^*]|\\*(?!/))*\\*/)\\s*)*export\\s+const\\s+meta\\b")
}
