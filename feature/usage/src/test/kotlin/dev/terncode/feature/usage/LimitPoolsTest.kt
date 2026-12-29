package dev.terncode.feature.usage

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LimitPoolsTest {
    private val now = Instant.parse("2026-12-01T12:00:00Z")

    private fun window(id: String, kind: String, used: Double, inMinutes: Long?, minutes: Long?) = LimitWindow(id, used.toInt(), null, "", id, kind, used, inMinutes?.let { now.plusSeconds(it * 60) }, minutes)
    private fun account(key: String, plan: String, vararg windows: LimitWindow, driver: String = "claudeAgent") = LimitAccount(key, driver, key, "", windows.toList(), "", null, 0, "e", key, plan = plan, checkedAt = now)

    @Test
    fun `accounts of one agent are one limit, weighed by their plans when all are known`() {
        val pro = account("pro", "Pro", window("five_hour", "session", 100.0, 60, 300))
        val max = account("max", "Max", window("five_hour", "session", 40.0, 150, 300))
        val w = LimitPools.of(listOf(max, pro), now).single().windows.single()
        assertEquals(50, w.left) // (100 * 1 + 40 * 5) / 6 used
        assertEquals(listOf("pro", "max"), w.columns.map { it?.account?.key }, "the next to reset is the first")
        assertEquals(17, w.next?.percent)
        val unknown = LimitPools.of(listOf(max, pro.copy(plan = "?")), now).single().windows.single()
        assertEquals(30, unknown.left)
    }

    @Test
    fun `a session of a used-up week is of no use until the week resets`() {
        val a = account("a", "Max", window("five_hour", "session", 10.0, 60, 300), window("seven_day", "weekly", 100.0, 600, 10_080))
        val session = LimitPools.of(listOf(a), now).single().windows.first { it.kind == "session" }
        assertEquals(0, session.left)
        assertEquals(now.plusSeconds(600 * 60), session.next?.at)
        assertNull(session.pace)
    }
}
