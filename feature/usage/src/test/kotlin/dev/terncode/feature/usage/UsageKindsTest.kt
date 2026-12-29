package dev.terncode.feature.usage

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class UsageKindsTest {
    private val window = UsageWindow.of(30, Instant.parse("2026-12-01T12:00:00Z"), ZoneId.of("UTC"))

    private fun bucket(cost: Double, extra: String) =
        """{"day":"2026-12-01","provider":"claude","model":"opus","totals":{"uncachedInputTokens":10,"cachedInputTokens":20,"cacheCreationTokens":5,"outputTokens":7,"reasoningTokens":6},"costUsd":$cost,"cacheSavingsUsd":0,"records":2,"unpricedRecords":0$extra}"""

    private fun usage(vararg buckets: String) = UsageMerge.of(
        listOf(Summary("a", "a", Json.parseToJsonElement("""{"contractVersion":6,"readAt":"x","sources":[{"fingerprint":{"hostId":"h","provider":"claude","resolvedHomePath":"/h","volumeId":"v"},"status":"ok","distinctSessions":1}],"buckets":[${buckets.joinToString(",")}]}"""))),
        window,
    )

    @Test
    fun `cost by type adds the split categories and keeps what is left as Other, as T3's merge does`() {
        val u = usage(bucket(10.0, ""","categoryCostUsd":{"input":2,"cacheRead":1,"cacheWrite":0.5,"output":4}"""), bucket(3.0, ""))
        assertEquals(listOf("Input" to 2.0, "Cache read" to 1.0, "Cache write" to 0.5, "Output" to 4.0, "Other" to 5.5), u.kinds.byType.map { it.name to it.cost })
    }

    private val config = Json.parseToJsonElement(
        """{"providers":[{"instanceId":"claude","driver":"claudeAgent","enabled":true},{"instanceId":"off","driver":"codex","enabled":false},{"instanceId":"codex","driver":"codex","enabled":true}],
        "settings":{"providerInstances":{"codex":{"driver":"codex","usageAccess":"denied"},"claude":{"driver":"claudeAgent","displayName":"Work"}}}}""",
    )

    @Test
    fun `only agents still on and not answered yet are asked about, as T3's unansweredUsageAccessRequests`() {
        val summary = Json.parseToJsonElement("""{"accessRequests":[{"instanceId":"claude","driver":"claudeAgent","provider":"claude","paths":[]},{"instanceId":"off","driver":"codex","provider":"codex","paths":[]},{"instanceId":"codex","driver":"codex","provider":"codex","paths":[]}]}""")
        val asks = UsageAccess.asks("env", "PC", summary, config)
        assertEquals(listOf("claude"), asks.map { it.instanceId })
        assertEquals(emptyList<AccessAsk>(), UsageAccess.asks("env", "PC", summary, null), "nothing is asked before the settings are known")
    }

    @Test
    fun `an answer rewrites the saved instance with usageAccess, or makes one of the driver`() {
        val saved = UsageAccess.update(AccessAsk("env", "PC", "claude", "claudeAgent", "Work"), config, allowed = true).getValue("providerInstanceMutation").jsonObject
        assertEquals("upsert", saved.getValue("operation").jsonPrimitive.content)
        val instance = saved.getValue("instance").jsonObject
        assertEquals("Work", instance.getValue("displayName").jsonPrimitive.content)
        assertEquals("allowed", instance.getValue("usageAccess").jsonPrimitive.content)
        val made = UsageAccess.update(AccessAsk("env", "PC", "grok", "grok", "Grok"), config, allowed = false).getValue("providerInstanceMutation").jsonObject.getValue("instance").jsonObject
        assertEquals(mapOf("driver" to "grok", "usageAccess" to "denied"), made.mapValues { it.value.jsonPrimitive.content })
    }

    @Test
    fun `what caching saved is unknown, not nothing, where a cached token has no price`() {
        fun savings(vararg b: String) = usage(*b).totals.savings
        assertEquals(SavingsKnown.All, savings(bucket(1.0, ""","pricedCachedInputTokens":20""")))
        assertEquals(SavingsKnown.Some, savings(bucket(1.0, ""","pricedCachedInputTokens":20"""), bucket(0.0, ""","pricedCachedInputTokens":0""")))
        assertEquals(SavingsKnown.None, savings(bucket(0.0, ""","pricedCachedInputTokens":0""")))
        assertEquals(SavingsKnown.None, savings(bucket(3.0, "")))
    }

    @Test
    fun `a hidden agent is out of every sum, and thinking stands apart from the other output`() {
        val u = usage(bucket(3.0, ""))
        assertEquals(listOf("Input" to 10L, "Cache read" to 20L, "Cache write" to 5L, "Thinking" to 6L, "Other output" to 1L), u.kinds.byTokens.map { it.name to it.tokens })
        assertEquals(1L to 1L, u.sessions to u.providers.single().sessions)
        val none = UsageMerge.of(listOf(Summary("a", "a", Json.parseToJsonElement("""{"contractVersion":6,"readAt":"x","sources":[{"fingerprint":{"hostId":"h","provider":"claude","resolvedHomePath":"/h","volumeId":"v"},"status":"ok","distinctSessions":1}],"buckets":[${bucket(3.0, "")}]}"""))), window, setOf("claude"))
        assertEquals(0.0 to 0L, none.cost to none.sessions)
        assertEquals(emptyList<Share>(), none.providers)
    }
}
