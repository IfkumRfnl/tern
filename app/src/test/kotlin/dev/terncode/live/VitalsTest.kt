package dev.terncode.live

import dev.terncode.feature.usage.Limits
import dev.terncode.shell.Hidden
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class VitalsTest {
    private fun json(s: String) = Json.parseToJsonElement(s)

    @Test
    fun `the fullest limit`() {
        val config = json("""{"providers":[{"enabled":true,"installed":true,"driver":"claudeAgent","instanceId":"c","usageLimits":{"windows":[{"label":"5 hour","usedPercent":62.4},{"label":"Weekly","usedPercent":31}]}}]}""")
        val chip = Vitals.meters(Limits.of("e", "m", config, Instant.EPOCH, ZoneOffset.UTC)).single()
        assertEquals("5h", chip.window)
        assertEquals(62, chip.percent)
        assertEquals("claudeAgent", chip.driver)
        assertEquals(emptyList<Any>(), Vitals.meters(emptyList()))
    }

    @Test
    fun `one meter for each kind of agent, its fullest limit across accounts`() {
        val one = json("""{"providers":[{"enabled":true,"installed":true,"driver":"claudeAgent","instanceId":"c","usageLimits":{"windows":[{"label":"5 hour","usedPercent":20}]}},{"enabled":true,"installed":true,"driver":"codex","instanceId":"x","usageLimits":{"windows":[{"label":"Weekly","usedPercent":7}]}}]}""")
        val two = json("""{"providers":[{"enabled":true,"installed":true,"driver":"claudeAgent","instanceId":"c2","usageLimits":{"windows":[{"label":"Weekly","usedPercent":71}]}}]}""")
        val meters = Vitals.meters(Limits.of("e1", "m1", one, Instant.EPOCH, ZoneOffset.UTC) + Limits.of("e2", "m2", two, Instant.EPOCH, ZoneOffset.UTC))
        assertEquals(listOf("claudeAgent" to 71, "codex" to 7), meters.map { it.driver to it.percent })
    }

    @Test
    fun `a strained machine, and what is put away of it`() {
        val p = json("""{"memory":"severe","cpu":"elevated","io":"none","disk":"severe","diskFreeBytes":1073741824,"heaviestAgents":[{"threadId":"t","agent":"codex","memoryBytes":3221225472,"cpuCores":1.5},{"threadId":null,"agent":"claude","memoryBytes":10485760,"cpuCores":null}],"severeSince":{"memory":5,"disk":6}}""")
        val s = Vitals.strain("e", "PC", p) { if (it == "t") "Fix it" else null }!!
        assertEquals(listOf("memory", "disk"), s.kinds)
        assertEquals(listOf("Fix it" to "3.0 GB", "Claude" to "10 MB"), s.agents.map { it.title to it.usage })
        assertNull(Vitals.strain("e", "PC", json("""{"memory":"elevated"}""")) { null })
        // A Mac's own warning decides about memory, whichever way.
        assertEquals(mapOf("memory" to 7L), Vitals.strain("e", "Mac", json("""{"memory":"elevated","macOSMemory":{"since":7,"agentBytes":null}}""")) { null }!!.since)
        assertNull(Vitals.strain("e", "Mac", json("""{"memory":"severe","macOSMemory":null}""")) { null })
        assertEquals(s.kinds, Hidden.left(s, emptyList(), 100))
        val hidden = Hidden.with(emptyList(), listOf(s), null, 100)
        assertEquals(emptyList<String>(), Hidden.left(s, hidden, 100))
        // The trouble ended and came back.
        assertEquals(listOf("memory"), Hidden.left(s.copy(since = mapOf("memory" to 9L, "disk" to 6L)), hidden, 100))
        val hour = Hidden.with(hidden, listOf(s), 200, 100)
        assertEquals(2, hour.size)
        assertEquals(emptyList<String>(), Hidden.left(s, hour, 199))
        assertEquals(s.kinds, Hidden.left(s, hour, 200))
    }
}
