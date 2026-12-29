package dev.terncode.feature.usage

import java.time.Instant
import java.time.ZoneId
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class UsageTest {
    private val zone = ZoneId.of("UTC")
    private val now = Instant.parse("2026-12-01T12:00:00Z")

    private fun summary(env: String, host: String, cost: Double, readAt: String, status: String = "ok") = Summary(
        env, env,
        Json.parseToJsonElement(
            """{"contractVersion":6,"readAt":"$readAt","sources":[{"fingerprint":{"hostId":"$host","provider":"claude","resolvedHomePath":"/h","volumeId":"v"},"status":"$status","distinctSessions":3}],
            "buckets":[{"day":"2026-12-01","provider":"claude","model":"opus","sourcePath":"/h","totals":{"uncachedInputTokens":10,"cachedInputTokens":20,"cacheCreationTokens":5,"outputTokens":7,"reasoningTokens":6},"costUsd":$cost,"cacheSavingsUsd":1,"records":2,"unpricedRecords":0}]}""",
        ),
    )

    @Test
    fun `a folder that two machines read counts once, the later look at it`() {
        val window = UsageWindow.of(7, now, zone)
        val both = UsageMerge.of(listOf(summary("a", "host", 1.0, "2026-12-01T10:00:00Z"), summary("b", "host", 2.0, "2026-12-01T11:00:00Z")), window)
        assertEquals(2.0, both.cost)
        assertEquals(42, both.tokens)
        assertEquals(3, both.sessions)
        assertEquals(7, both.bars.size)
        assertEquals(3.0, UsageMerge.of(listOf(summary("a", "host", 1.0, "2026-12-01T10:00:00Z"), summary("b", "other", 2.0, "2026-12-01T11:00:00Z")), window).cost)
        assertEquals(1.0, UsageMerge.of(listOf(summary("a", "host", 1.0, "2026-12-01T10:00:00Z"), summary("b", "host", 2.0, "2026-12-01T11:00:00Z", "partial")), window).cost, "a whole scan before a part of one")
        val old = UsageMerge.of(listOf(Summary("a", "a", Json.parseToJsonElement("""{"contractVersion":3}"""))), window)
        assertTrue(old.notes.single().contains("too old"))
    }

    @Test
    fun `an account that two machines know is there once`() {
        fun config(checked: String, used: Int) = Json.parseToJsonElement(
            """{"providers":[{"instanceId":"c","driver":"claudeAgent","enabled":true,"installed":true,"displayName":"Claude","auth":{"email":"A@b.c"},
            "usageLimits":{"checkedAt":"$checked","windows":[{"id":"5h","kind":"session","label":"5 hours","usedPercent":$used,"resetsAt":"2026-12-01T14:30:00Z","windowDurationMins":300}]}}]}""",
        )
        val all = listOf(config("2026-12-01T11:00:00Z", 40), config("2026-12-01T11:30:00Z", 62)).mapIndexed { i, c -> Limits.of("e$i", "m$i", c, now, zone).single() to "2026-12-01T11:${i * 3}0:00Z" }
        val one = Limits.merged(all).single()
        val w = one.windows.single()
        assertEquals(62 to 50, w.used to w.elapsed)
        assertTrue(w.isAhead)
        assertEquals("Resets 2:30 PM", w.resets)
    }

    @Test
    fun `numbers as they are said`() {
        assertEquals(listOf("999", "1K", "12.3K", "1M", "1.25B"), listOf(999L, 1000L, 12_300L, 999_999L, 1_250_000_000L).map(UsageWords::tokens))
        assertEquals(listOf("$0.50", "$1,234"), listOf(0.5, 1234.4).map(UsageWords::money))
        assertEquals(listOf(1.0, 4.0, 100.0), listOf(0.0, 3.2, 96.0).map(::nice))
    }
}
