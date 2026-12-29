// Follows T3 Code packages/client-runtime/src/state/contextWindow.ts (deriveLatestContextWindowSnapshot,
// compactBeforeSendTokens) at a721f863 (MIT, see NOTICE).
package dev.terncode.live

import dev.terncode.feature.composer.sync.ServerCatalog
import dev.terncode.protocol.model.CompactionItem
import dev.terncode.protocol.model.ItemStatus
import dev.terncode.protocol.model.RequestStatus
import dev.terncode.protocol.model.RunStatus
import dev.terncode.protocol.model.UserMessageItem
import dev.terncode.sync.thread.ThreadData
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** How full a thread's context is, by what its provider said last. [updatedAt] in ms; [cacheTtl]: how long its prompt cache lives. */
internal class ContextSnapshot(val used: Long, val max: Long?, val updatedAt: Long, val cacheTtl: Long?)

/**
 * T3's offer to compact before a send: a Claude thread that was quiet longer than its prompt cache lives, with at least
 * 200k tokens in it, is compacted first unless the user keeps its whole history.
 */
internal object ResumeCompaction {
    const val MIN_TOKENS = 200_000L
    const val FALLBACK_TTL = 70 * 60_000L

    fun snapshot(data: ThreadData): ContextSnapshot? {
        val records = data.records
        val active = data.thread.activeProviderThreadId
        val providerThread = records.providerThreads.firstOrNull { it.id == active }
        var live: JsonObject? = null
        var liveAt = Long.MIN_VALUE
        for (turn in records.providerTurns) {
            if (providerThread != null && turn.providerThreadId != providerThread.id) continue
            val usage = turn.tokenUsage?.let { obj(it.toString()) } ?: continue
            val at = millis(usage.text("updatedAt")) ?: continue
            // Ties go to the later one, as live updates are added at the end.
            if (at >= liveAt) {
                live = usage
                liveAt = at
            }
        }
        val usage = providerThread?.contextUsage?.let { obj(it.toString()) }
        val usageAt = if (live != null) liveAt else if (usage != null) millis(providerThread.updatedAt) else null
        val compaction = data.items.lastOrNull { it is CompactionItem && it.status == ItemStatus.Completed && !isRetired(it.providerThreadId, providerThread?.id) } as CompactionItem?
        if (compaction != null) {
            val at = millis(compaction.completedAt ?: compaction.updatedAt)
            // What was said before the compaction is of the context it dropped.
            if (at != null && (usageAt == null || at > usageAt)) {
                val after = compaction.afterTokenCount
                if (after != null && after >= 0) return ContextSnapshot(after, live?.long("maxTokens") ?: usage?.long("maxTokens"), at, null)
            }
        }
        if (live != null) return ContextSnapshot(maxOf(0, live.long("usedTokens") ?: 0), live.long("maxTokens"), liveAt, live.long("promptCacheTtlMs"))
        if (usage != null && usageAt != null) return ContextSnapshot(usage.long("usedTokens") ?: 0, usage.long("maxTokens"), usageAt, null)
        val earlier = data.items.lastOrNull { it is CompactionItem && !isRetired(it.providerThreadId, providerThread?.id) && it.afterTokenCount != null } as CompactionItem?
        return earlier?.let { c -> millis(c.startedAt ?: c.updatedAt)?.let { ContextSnapshot(c.afterTokenCount ?: 0, null, it, null) } }
    }

    /**
     * The tokens that a plain send into [data] compacts first, or null when it is sent as it is. [instanceId]: the provider
     * the message goes to; [idle]: nothing runs, nothing waits in the queue or the outbox.
     */
    fun tokens(data: ThreadData, instanceId: String, catalog: ServerCatalog, commands: List<dev.terncode.feature.composer.model.SlashCommand>, idle: Boolean, now: Long): Long? = decide(data, instanceId, catalog, commands, idle, now).first

    /** The tokens, or why not: the second says which condition held it back. */
    fun decide(data: ThreadData, instanceId: String, catalog: ServerCatalog, commands: List<dev.terncode.feature.composer.model.SlashCommand>, idle: Boolean, now: Long): Pair<Long?, String> {
        if (!idle) return null to "busy"
        if (catalog.driver(instanceId) != CLAUDE) return null to "driver"
        // Another provider: the send hands the thread over and starts that one fresh.
        if (instanceId != data.thread.modelSelection.instanceId) return null to "other instance"
        if (mode(catalog, instanceId) == OFF) return null to "off"
        if (commands.none { it.name == COMPACT }) return null to "no compact command"
        val records = data.records
        if (records.requests.any { it.status == RequestStatus.Pending }) return null to "request"
        if (records.runs.any { it.status == RunStatus.Queued && it.queueHeld }) return null to "held"
        val said = data.items.any { it is UserMessageItem && (it.text.trim().lowercase() != "/$COMPACT" || it.attachments.isNotEmpty()) }
        if (!said && records.runs.none { it.status != RunStatus.RolledBack && it.startedAt != null }) return null to "nothing said"
        val snap = snapshot(data) ?: return null to "no usage"
        if (snap.used < MIN_TOKENS) return null to "small"
        return if (now - snap.updatedAt >= (snap.cacheTtl ?: FALLBACK_TTL)) snap.used to "offered" else null to "cache alive"
    }

    /** When [tokens] may first say yes, for a thread that is quiet now; null when time changes nothing. */
    fun expiresAt(data: ThreadData): Long? = snapshot(data)?.takeIf { it.used >= MIN_TOKENS }?.let { it.updatedAt + (it.cacheTtl ?: FALLBACK_TTL) }

    /** T3's `resolveIdleCompaction`: the provider's own choice, else the machine's. */
    private fun mode(catalog: ServerCatalog, instanceId: String): String {
        val settings = catalog.whole["settings"] as? JsonObject
        val own = ((settings?.get("providerInstances") as? JsonObject)?.get(instanceId) as? JsonObject)?.let { (it["config"] as? JsonObject)?.text("idleCompaction") }
        if (own != null && own != "default") return own
        settings?.text("idleCompaction")?.let { return it }
        return when (val legacy = settings?.get("compactIdleThreads")) {
            is JsonPrimitive -> if (legacy.isString) legacy.content else if (legacy.content == "true") "beforeCacheExpires" else "onReturn"
            else -> "onReturn"
        }
    }

    private fun isRetired(itemProviderThread: String?, active: String?) = active != null && itemProviderThread != null && itemProviderThread != active

    private fun obj(text: String): JsonObject? = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.long(name: String): Long? = (this[name] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }

    private fun millis(text: String?): Long? = text?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    private const val CLAUDE = "claudeAgent"
    private const val COMPACT = "compact"
    private const val OFF = "off"
}
