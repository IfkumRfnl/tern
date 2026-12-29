// "By type" and "By speed" follow T3 Code packages/shared/src/usageMerge.ts (categoryCost, speedCost) and
// apps/mobile/src/features/usage/UsageRouteScreen.tsx (CostSection, TokensSection); the access prompt follows
// packages/client-runtime/src/state/usageAccess.ts (unansweredUsageAccessRequests, usageAccessReadsLabel) and
// packages/contracts/src/providerInstance.ts (withProviderUsageAccess), all at bd8b92385 (MIT, see NOTICE).
package dev.terncode.feature.usage

import androidx.compose.runtime.Immutable
import dev.terncode.calls.at
import dev.terncode.calls.double
import dev.terncode.calls.flag
import dev.terncode.calls.get
import dev.terncode.calls.list
import dev.terncode.calls.long
import dev.terncode.calls.text
import dev.terncode.calls.words
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** One bucket's cost by type (input, cache read, cache write, output; null from older servers), by speed, and its tokens by kind. */
internal class KindCell(
    val types: DoubleArray? = null, val fast: Double = 0.0, val ultrafast: Double = 0.0, val premium: Double = 0.0,
    val tokens: LongArray = LongArray(5),
) {
    companion object {
        fun of(b: JsonElement): KindCell {
            val c = b["categoryCostUsd"]
            val types = c?.let { doubleArrayOf(it.double("input") ?: 0.0, it.double("cacheRead") ?: 0.0, it.double("cacheWrite") ?: 0.0, it.double("output") ?: 0.0) }
            val t = b["totals"]
            val tokens = TOKEN_KEYS.map { t.long(it) ?: 0 }.toLongArray()
            return KindCell(types, b.double("fastCostUsd") ?: 0.0, b.double("ultrafastCostUsd") ?: 0.0, b.double("speedPremiumUsd") ?: 0.0, tokens)
        }

        private val TOKEN_KEYS = listOf("uncachedInputTokens", "cachedInputTokens", "cacheCreationTokens", "outputTokens", "reasoningTokens")
    }
}

/** [byType] and [bySpeed] are cost shares; [premium] what the faster tiers cost above standard; [byTokens] the token kinds. */
@Immutable
data class UsageKinds(val byType: List<Share> = emptyList(), val bySpeed: List<Share> = emptyList(), val premium: Double = 0.0, val byTokens: List<Share> = emptyList(), val reasoning: Long = 0) {
    /** T3 shows the speed bar only when a faster tier was used. */
    val hasSpeed: Boolean get() = bySpeed.drop(1).any { it.cost > 0 }

    companion object {
        internal fun of(cells: List<KindCell>, cost: Double): UsageKinds {
            val types = DoubleArray(4)
            for (c in cells) c.types?.forEachIndexed { i, v -> types[i] += v }
            // Reported cost with no rates to split it, or from older servers. Below a cent it is rounding, not usage.
            val unsplit = maxOf(0.0, cost - types.sum()).takeIf { it >= 0.005 } ?: 0.0
            val fast = cells.sumOf { it.fast }
            val ultrafast = cells.sumOf { it.ultrafast }
            val tokens = LongArray(5)
            for (c in cells) c.tokens.forEachIndexed { i, v -> tokens[i] += v }
            return UsageKinds(
                byType = (TYPES.mapIndexed { i, name -> share(name, types[i], 0) } + share("Other", unsplit, 0)).filter { it.cost > 0 },
                bySpeed = listOf(share("Standard", maxOf(0.0, cost - fast - ultrafast), 0), share("Fast", fast, 0), share("Ultrafast", ultrafast, 0)),
                premium = cells.sumOf { it.premium },
                // Thinking is a part of the output: it is shown apart, so the rest is called so.
                byTokens = minOf(tokens[3], tokens[4]).let { thinking ->
                    TOKENS.mapIndexed { i, name -> share(name, 0.0, tokens[i]) } + share("Thinking", 0.0, thinking) + share(if (thinking > 0) "Other output" else "Output", 0.0, tokens[3] - thinking)
                }.filter { it.tokens > 0 },
                reasoning = tokens[4],
            )
        }

        private fun share(name: String, cost: Double, tokens: Long) = Share(name, "", cost, tokens)
        private val TYPES = listOf("Input", "Cache read", "Cache write", "Output")
        private val TOKENS = listOf("Input", "Cache read", "Cache write")
    }
}

/** An agent whose usage T3 has not been allowed to read on a machine; nothing of it was read. */
@Immutable
data class AccessAsk(val environmentId: String, val machine: String, val instanceId: String, val driver: String, val name: String) {
    val key: String get() = "$environmentId\u0000$instanceId"

    /** T3 `usageAccessReadsLabel`: what a yes lets T3 read. */
    val reads: String get() = when (driver) {
        "claudeAgent", "grok" -> "Session history and sign-in"
        "opencode" -> "Usage database and Go key"
        "antigravity" -> "Conversation history"
        "cursor" -> "Account usage from Cursor"
        else -> "Session history"
    }
}

object UsageAccess {
    /**
     * T3 `unansweredUsageAccessRequests`: what a summary asks that the live settings have no answer for, of agents still
     * there and on. Nothing is asked before the settings are known: an answer is saved by rewriting the instance from them.
     */
    fun asks(environmentId: String, machine: String, summary: JsonElement?, config: JsonElement?): List<AccessAsk> {
        if (config == null || config.at("settings") == null) return emptyList()
        val instances = config.at("settings").at("providerInstances")
        return summary.list("accessRequests").mapNotNull { r ->
            val id = r.words("instanceId")
            val provider = config.list("providers").firstOrNull { it.text("instanceId") == id && it.flag("enabled") } ?: return@mapNotNull null
            if (instances.at(id)?.get("usageAccess") != null) return@mapNotNull null
            AccessAsk(environmentId, machine, id, r.words("driver"), provider.text("displayName") ?: Limits.kind(r.words("driver")))
        }
    }

    /** T3 `withProviderUsageAccess` in a settings update: the instance as saved, or a new one of that driver, with the answer. */
    fun update(ask: AccessAsk, config: JsonElement?, allowed: Boolean): JsonObject {
        val saved = config.at("settings").at("providerInstances").at(ask.instanceId) as? JsonObject
        val instance = JsonObject((saved ?: JsonObject(mapOf("driver" to JsonPrimitive(ask.driver)))) + ("usageAccess" to JsonPrimitive(if (allowed) "allowed" else "denied")))
        return buildJsonObject {
            putJsonObject("patch") { }
            putJsonObject("providerInstanceMutation") {
                put("operation", "upsert")
                put("instanceId", ask.instanceId)
                put("instance", instance)
            }
        }
    }
}
