package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.sync.Starting
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.Subagent
import dev.terncode.protocol.model.SubagentItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

enum class AgentTone { Working, Completed, Failed, Stopped }

/**
 * A helper the agent started, as T3's card shows it (`SubagentRow.tsx`, `threadAgentsPresentation.ts`): its title, how
 * it stands and where, how long it took, the model, and the start of what it said last. [link] opens its thread.
 * [driver] and [modelId] pick the maker's mark before the model; [since]: when it started, while it works, for a clock.
 */
data class AgentCard(
    val title: String,
    val status: String,
    val tone: AgentTone,
    val runsOn: String? = null,
    val took: String? = null,
    val model: String? = null,
    val detail: String? = null,
    val link: String? = null,
    val driver: String = "",
    val modelId: String = "",
    val since: Long = 0L,
    /** The record's id, for a Stop; empty for a card of the feed. */
    val id: String = "",
    /** T3's `resolveSubagentStopTarget` offers one. */
    val canStop: Boolean = false,
    /** Of a workflow's coordinator: its phases and agents. */
    val workflow: WorkflowGroup? = null,
    /** The provider account it runs on, and the machine that has it where that is another one. */
    val instance: String = "",
    val runsIn: String = "",
) {
    /** It failed or waits for somebody: it stays in sight whatever is folded (T3 `mobileAgentRows`). */
    val urgent: Boolean get() = tone == AgentTone.Failed || status == "Waiting"
}

internal object Agents {
    fun cardOf(item: SubagentItem, record: Subagent?): AgentCard {
        // The thread's own record is live; the item in the feed may lag behind it, as T3 reads `liveAgents` first.
        val status = record?.status?.takeIf { it != ItemStatus.Unknown } ?: item.status
        val over = status in OVER
        val from = millis(record?.startedAt) ?: millis(item.startedAt)
        val took = if (!over) null else {
            val to = millis(record?.completedAt) ?: millis(item.completedAt)
            if (from != null && to != null && to - from >= 1000) elapsed(to - from) else null
        }
        val remote = item.remoteChild ?: record?.remoteChild
        val child = item.childThreadId ?: record?.childThreadId
        return AgentCard(
            title = titleOf(item.title ?: record?.title, item.prompt.ifEmpty { record?.prompt.orEmpty() }),
            status = statusOf(status),
            tone = toneOf(status),
            runsOn = remote?.label?.trim()?.takeIf { it.isNotEmpty() },
            took = took,
            model = record?.let(::modelOf),
            detail = detailOf(over, record?.result ?: item.result, record?.progress ?: item.progress),
            link = linkOf(child, remote),
            // A remote task's own driver is only a "remote" label: its model says whose it is.
            driver = if (remote != null) "" else record?.driver?.ifEmpty { null } ?: item.driver,
            modelId = (record?.model ?: record?.modelSelection?.model).orEmpty(),
            since = if (over || from == null) 0L else from,
            instance = record?.providerInstanceId.orEmpty(),
            runsIn = remote?.environmentId.orEmpty(),
        )
    }

    /** A row of the agents sheet, from the thread's own record: `SubagentRow`. */
    fun cardOf(record: Subagent): AgentCard {
        val over = record.status in OVER
        val from = millis(record.startedAt)
        val to = millis(record.completedAt)
        val took = if (over && from != null && to != null && to - from >= 1000) elapsed(to - from) else null
        val remote = record.remoteChild
        return AgentCard(
            // T3's sheet names an agent with neither title nor prompt "Subagent"; the feed's card says "Agent".
            title = if (record.title.isNullOrBlank() && record.prompt.isBlank()) "Subagent" else titleOf(record.title, record.prompt),
            status = statusOf(record.status),
            tone = toneOf(record.status),
            runsOn = remote?.label?.trim()?.takeIf { it.isNotEmpty() },
            took = took,
            model = modelOf(record),
            detail = detailOf(over, record.result, record.progress),
            link = linkOf(record.childThreadId, remote),
            driver = if (remote != null) "" else record.driver,
            modelId = (record.model ?: record.modelSelection?.model).orEmpty(),
            since = if (over || from == null || !TurnAgents.isActive(record.status)) 0L else from,
            id = record.id,
            canStop = TurnAgents.canStop(record),
            workflow = Workflows.group(record),
            instance = record.providerInstanceId,
            runsIn = remote?.environmentId.orEmpty(),
        )
    }

    private fun linkOf(child: String?, remote: dev.terncode.protocol.model.RemoteChild?): String? = when {
        child != null -> "t3-thread://v1/$child"
        remote != null && remote.environmentId.isNotEmpty() && remote.threadId.isNotEmpty() -> "t3-thread://v2/${remote.environmentId}/${remote.threadId}"
        else -> null
    }

    /** `formatSubagentDisplayTitle`, or the prompt cut at 80 as `promptTitle`. */
    internal fun titleOf(title: String?, prompt: String): String {
        val t = title?.trim().orEmpty().replace(SUBAGENT, "")
        if (t.isNotEmpty()) {
            val path = ROOT_PATH.matchEntire(t) ?: return t
            return path.groupValues[1].replace(Regex("[_\\s]+"), " ").trim().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } }.ifEmpty { t }
        }
        val p = prompt.trim()
        return when {
            p.isEmpty() -> "Agent"
            p.length <= 80 -> oneLine(p)
            else -> oneLine(p.take(if (p[76].isHighSurrogate()) 76 else 77)) + "..."
        }
    }

    private fun statusOf(status: ItemStatus) = when (status) {
        ItemStatus.Pending, ItemStatus.Running -> "Working"
        ItemStatus.Waiting -> "Waiting"
        ItemStatus.Idle -> "Idle"
        ItemStatus.Completed -> "Completed"
        ItemStatus.Failed -> "Failed"
        ItemStatus.Cancelled -> "Cancelled"
        ItemStatus.Interrupted -> "Interrupted"
        ItemStatus.Unknown -> "Working"
    }

    private fun toneOf(status: ItemStatus) = when (status) {
        ItemStatus.Completed -> AgentTone.Completed
        ItemStatus.Failed -> AgentTone.Failed
        ItemStatus.Cancelled, ItemStatus.Interrupted, ItemStatus.Idle -> AgentTone.Stopped
        else -> AgentTone.Working
    }

    /**
     * What it said last, in one stretch of words without marks: `subagentDetailPreview` and `subagentCardDetail`. Beyond
     * T3, which leaves them, emphasis, headings and quote marks go too: the preview is plain text.
     */
    internal fun detailOf(over: Boolean, result: String?, progress: String?): String? {
        val preferred = if (over) result else progress
        val fallback = if (over) progress else result
        val raw = preferred?.trimStart()?.takeIf { it.isNotEmpty() } ?: fallback?.trimStart()?.takeIf { it.isNotEmpty() } ?: return null
        if (ENDED.containsMatchIn(raw)) return null
        val text = raw.take(PREVIEW)
            .replace(LINK) { it.groupValues[1] }
            .replace("`", "")
            .replace(BULLET, "")
            .let(::plain)
            .replace(Regex("\\s+"), " ")
            .trim()
        return text.ifEmpty { null }
    }

    /** Markdown's marks of emphasis, headings and quotes, without what they mark. */
    private fun plain(text: String): String = text
        .replace(HEADING, "")
        .replace(QUOTE, "")
        .replace(STRONG) { it.groupValues[2] }
        .replace(EMPHASIS) { it.groupValues[2] }

    /** "Claude · Opus 5.5 · High": the provider by T3's `PROVIDER_DISPLAY_NAMES`, so `claudeAgent` is "Claude". */
    private fun modelOf(record: Subagent): String? {
        val provider = providerName(record.driver)
        val model = (record.model ?: record.modelSelection?.model)?.trim()?.takeIf { it.isNotEmpty() }?.let(::modelName)
        val effort = record.modelSelection?.options?.let { raw -> runCatching { effortOf(raw.parse()) }.getOrNull() }?.let { EFFORTS[it] ?: it.replaceFirstChar { c -> c.uppercaseChar() } }
        return listOfNotNull(provider, model, effort).joinToString(" · ").ifEmpty { null }
    }

    internal fun providerName(driver: String): String? = Starting.NAMES[driver]
        ?: PROVIDERS[driver.lowercase()] ?: driver.replaceFirstChar { it.uppercaseChar() }.takeIf { it.isNotEmpty() }

    /** `claude-opus-5-5` as "Opus 5.5"; other names as they are. */
    internal fun modelName(id: String): String {
        if (!id.startsWith("claude-")) return id
        val parts = id.removePrefix("claude-").split('-').filter { !(it.length == 8 && it.all(Char::isDigit)) }
        val words = parts.takeWhile { p -> p.any { !it.isDigit() } }
        val version = parts.drop(words.size).filter { p -> p.all(Char::isDigit) }
        if (words.isEmpty()) return id
        return (words.joinToString(" ") { w -> w.replaceFirstChar { it.uppercaseChar() } } + if (version.isEmpty()) "" else " " + version.joinToString(".")).trim()
    }

    /** As an object, `{"effort": "high"}`, or as a list of `{"id": "effort", "value": "high"}`. */
    private fun effortOf(e: kotlinx.serialization.json.JsonElement): String? = when (e) {
        is JsonObject -> (e["effort"] as? JsonPrimitive)?.contentOrNull ?: (e["reasoningEffort"] as? JsonPrimitive)?.contentOrNull
        is JsonArray -> e.firstNotNullOfOrNull { o ->
            (o as? JsonObject)?.takeIf { (it["id"] as? JsonPrimitive)?.contentOrNull == "effort" }?.let { (it["value"] as? JsonPrimitive)?.contentOrNull }
        }
        else -> null
    }

    private val OVER = setOf(ItemStatus.Completed, ItemStatus.Failed, ItemStatus.Cancelled, ItemStatus.Interrupted)
    private val SUBAGENT = Regex("^Subagent:\\s*", RegexOption.IGNORE_CASE)
    private val ROOT_PATH = Regex("^/root/(?:[^/]+/)*([^/]+)/?$")
    private val ENDED = Regex("^Child task ended with status\\b", RegexOption.IGNORE_CASE)
    private val LINK = Regex("!?\\[([^\\]]+)\\]\\([^)]*\\)")
    private val BULLET = Regex("(?m)^[ \\t]*[-*][ \\t]+")
    private val HEADING = Regex("(?m)^[ \\t]{0,3}#{1,6}[ \\t]+")
    private val QUOTE = Regex("(?m)^[ \\t]{0,3}>[ \\t]?")
    private val STRONG = Regex("(\\*\\*|__|~~)(?=\\S)(.+?)(?<=\\S)\\1")
    private val EMPHASIS = Regex("(?<![\\w*_])([*_])(?=[^\\s*_])([^*_\\n]+?)(?<=[^\\s*_])\\1(?![\\w*_])")
    private const val PREVIEW = 600
    private val PROVIDERS = mapOf("claude" to "Claude", "codex" to "Codex", "cursor" to "Cursor", "opencode" to "OpenCode", "gemini" to "Gemini")
    private val EFFORTS = mapOf("low" to "Low", "medium" to "Medium", "high" to "High", "xhigh" to "Extra High", "max" to "Max", "ultra" to "Ultra", "minimal" to "Minimal")
}
