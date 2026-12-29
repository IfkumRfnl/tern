package dev.terncode.feature.workflows

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FlowTest {
    private fun step(name: String, kind: String, from: String, to: String?, status: String = if (to == null) "running" else "completed") =
        Step(name, kind, status, 1, "", null, "", null, "2026-12-01T00:00:${from}Z", to?.let { "2026-12-01T00:00:${it}Z" }, null, "")

    private val run = Run("e", "r", "fix", "Fix", "running", "", null, "", null, "2026-12-01T00:00:00Z", null, null, false, null, "2026-12-01T00:00:59Z")

    /** Two agents at once read as one "in parallel" row; an invoked run replaces its start step; quick steps fold. */
    @Test
    fun `a flow groups what ran at once and folds the rest`() {
        val child = Run("e", "c", "review", "Review it", "completed", "", "r", "review", null, "2026-12-01T00:00:10Z", "2026-12-01T00:00:20Z", null, false, null)
        val steps = listOf(
            step("setup", "step", "00", "00"), step("read", "step", "00", "00"),
            step("review/start", "step", "01", "01"), step("review", "wait", "01", "20"),
            step("a", "agent", "21", "40"), step("b", "agent", "22", null),
            step("tidy", "step", "41", "41"),
        )
        val rows = feed(timeline(run, steps, listOf(child), 0L))
        assertEquals(4, rows.size)
        assertEquals(listOf("setup", "read"), (rows[0] as QuickSteps).steps.map { it.name })
        val invoked = rows[1] as Beat
        assertEquals("run" to "c", invoked.kind to invoked.child?.id)
        assertEquals(listOf("a", "b"), (rows[2] as Together).beats.map { it.name })
        assertEquals(listOf("tidy"), (rows[3] as QuickSteps).steps.map { it.name })
    }

    @Test
    fun `needs you narrows to a declared kind and keeps other last`() {
        val m = WorkflowsModel(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), { emptyList() }, {})
        val lists = RunLists("e").after(Json.parseToJsonElement(
            """{"workflows":[{"name":"fix","triggers":[],"asks":[{"kind":"ship","label":"Ship it"}]}],"runs":[{"runId":"r","workflow":"fix","title":"Fix","status":"waiting","startedAt":"2026-12-01T00:00:00Z","endedAt":null,"parentRunId":null}],""" +
                """"questions":[{"runId":"r","name":"q1","kind":"ship","request":{},"askedAt":"1"},{"runId":"r","name":"q2","kind":"odd","request":{},"askedAt":"2"},{"runId":"r","name":"q3","request":{},"askedAt":"3"}]}""",
        ))
        assertEquals(listOf("ship" to "Ship it"), lists.kinds["fix"])
        m.take(lists)
        assertEquals(listOf(AskKind("ship", "Ship it", 1), AskKind("", "Other", 2)), m.kinds)
        assertTrue(m.asks.filter { m.kindOf(it) == "" }.map { it.name } == listOf("q2", "q3"))
    }
}
