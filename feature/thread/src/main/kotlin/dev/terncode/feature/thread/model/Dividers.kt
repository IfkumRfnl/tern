// Ported from T3 Code apps/mobile/src/features/threads/ThreadFeed.tsx (the "New session" and model-switch dividers, the
// compaction row and `compactionLabel`), apps/mobile/src/features/threads/thread-handoff-row.tsx
// (`ThreadModelSwitchDivider`, `ThreadMovedDivider`), packages/client-runtime/src/handoff.ts (`resolveModelSwitchChange`)
// and packages/client-runtime/src/work-log/presentation.ts (`contextCompactionLabel`) at 2fe9f932, MIT, see NOTICE. Without
// the provider catalog a model is named from its id and an effort from what the selection states.
package dev.terncode.feature.thread.model

import dev.terncode.feature.thread.ThreadChoices
import dev.terncode.protocol.model.CompactionItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.ModelSelection
import dev.terncode.protocol.model.RawJson
import dev.terncode.protocol.model.UserMessageItem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A line across the thread where something about its context changed. */
internal class Divider(val mark: NoteMark, val text: String, val bad: Boolean = false)

internal object Dividers {
    /** What stands above a message: a fresh session. */
    fun above(item: UserMessageItem): List<Divider> = if (item.freshContext) listOf(Divider(NoteMark.Session, "New session")) else emptyList()

    /** The small note under the message that changed the model or effort (T3 #61227). */
    fun switchOf(item: UserMessageItem): String? = item.modelSwitch?.takeIf { !UserSays.isCompactCommand(item) }?.let { switched(it.from, it.to) }

    /** `resolveModelSwitchChange` and the divider's words: only what changed, "GPT-5.5 high → Opus 5.5". */
    fun switched(from: ModelSelection, to: ModelSelection): String? {
        val modelChanged = from.model != to.model
        val before = effortOf(from)
        val after = effortOf(to)
        val effort = before != null && after != null && before != after
        if (!modelChanged && !effort) return null
        fun describe(s: ModelSelection, e: String?) = listOfNotNull(if (modelChanged) Agents.modelName(s.model) else null, if (effort) e else null).joinToString(" ")
        return "${describe(from, before)} → ${describe(to, after)}"
    }

    /** The row of a compaction: what it saved, why T3 Code started it, or why it did not finish. */
    fun compaction(item: CompactionItem, idle: String?): Divider = when {
        item.status == ItemStatus.Failed -> Divider(NoteMark.Warning, "Context compaction failed" + (item.summary?.trim()?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""), bad = true)
        item.status == ItemStatus.Cancelled || item.status == ItemStatus.Interrupted -> Divider(NoteMark.Compact, "Context compaction stopped")
        isActive(item.status) -> Divider(NoteMark.Compact, idle?.let(UserSays::idleCompacting) ?: "Compacting context")
        else -> {
            val before = item.beforeTokenCount
            val after = item.afterTokenCount
            val title = idle?.let(UserSays::idleTitle) ?: "Context compacted"
            // Non-breaking spaces keep "549K → 16.8K tokens" on one line.
            Divider(NoteMark.Compact, if (before != null && after != null) "$title ${UserSays.tokens(before)} → ${UserSays.tokens(after)} tokens" else title)
        }
    }

    /** A `/compact` someone sent stands in for the compaction until the provider reports it. */
    fun compactCommand(): Divider = Divider(NoteMark.Compact, "Context compaction")

    /** `ThreadMovedDivider`: where a thread that moved picks up, with the machine it came from if this phone knows it. */
    fun moved(sender: RawJson?): Divider {
        val from = ((runCatching { sender?.parse() }.getOrNull() as? JsonObject)?.get("environmentId") as? JsonPrimitive)?.contentOrNull
        return Divider(NoteMark.Handoff, "Thread moved from ${from?.let(ThreadChoices.machineName)?.ifEmpty { null } ?: "another machine"}")
    }

    private fun effortOf(selection: ModelSelection): String? {
        val raw = selection.options ?: return null
        val tree = runCatching { raw.parse() }.getOrNull() ?: return null
        return effortIn(tree)
    }

    private fun effortIn(e: JsonElement): String? = when (e) {
        is JsonObject -> (e["effort"] as? JsonPrimitive ?: e["reasoningEffort"] as? JsonPrimitive)?.contentOrNull
        is JsonArray -> e.firstNotNullOfOrNull { o ->
            (o as? JsonObject)?.takeIf { (it["id"] as? JsonPrimitive)?.contentOrNull in EFFORT_IDS }?.let { (it["value"] as? JsonPrimitive)?.contentOrNull }
        }
        else -> null
    }

    private val EFFORT_IDS = setOf("effort", "reasoningEffort", "reasoning_effort")
}
